"""Work out which queries follow from the OWL axioms we use in the experiments"""

import hashlib
from dataclasses import dataclass
from itertools import combinations
from xml.etree import ElementTree as ET

from .io import require

OWL = "{http://www.w3.org/2002/07/owl#}"
RDF = "{http://www.w3.org/1999/02/22-rdf-syntax-ns#}"
RDFS = "{http://www.w3.org/2000/01/rdf-schema#}"
ABOUT = RDF + "about"
RESOURCE = RDF + "resource"


def class_indices(mask):
    """Read the class indices from the mask, starting with the lowest set bit"""
    while mask:
        bit = mask & -mask
        yield bit.bit_length() - 1
        mask ^= bit


def parse_expression(node, class_index, role_index):
    """Split the right side of an axiom into class names and (role, filler classes) pairs"""
    if node.tag in (RDFS + "subClassOf", OWL + "someValuesFrom"):
        name = node.get(RESOURCE)
        if name is None:
            child, = node
            return parse_expression(child, class_index, role_index)
    elif node.tag in (OWL + "Class", RDF + "Description"):
        name = node.get(ABOUT)
        if name is None:
            child, = node
            require(child.tag == OWL + "intersectionOf" and child.get(RDF + "parseType") == "Collection",
                    f"Unsupported anonymous class {ET.tostring(node)[:150]!r}")
            class_mask, edges = 0, []
            for part in child:
                part_classes, part_edges = parse_expression(part, class_index, role_index)
                class_mask |= part_classes
                edges.extend(part_edges)
            return class_mask, edges
    elif node.tag == OWL + "Restriction":
        prop, filler = node
        require(prop.tag == OWL + "onProperty" and filler.tag == OWL + "someValuesFrom",
                "Unsupported restriction")
        # in A ⊑ ∃r.B, B is a class name, so we can skip nested restrictions
        filler_classes, _ = parse_expression(filler, class_index, role_index)
        return 0, [(role_index[prop.attrib[RESOURCE]], filler_classes)]
    else:
        raise ValueError(f"Unsupported class expression {node.tag}")

    require(not len(node), f"Unexpected children of resource {name}")
    if name == "http://www.w3.org/2002/07/owl#Thing":
        return 0, []
    return 1 << class_index[name], []


@dataclass
class OntologyClosure:
    """Store multiple entailment answers in a single integer.

    Each bit represents a concept name. For example, for a given A and r,
    bit i is 1 if A ⊑ ∃r.classes[i] follows from the ontology, and 0 otherwise.
    """

    classes: tuple
    roles: tuple
    superclasses: tuple
    family_masks: dict

    def entails(self, family, left, middle, right):
        if family == "atomic":
            return bool(self.superclasses[left] & (1 << right))
        if family == "conjunction_right":
            required = (1 << middle) | (1 << right)
            return self.superclasses[left] & required == required
        if family == "existential_right":
            class_role = left * len(self.roles) + middle
            return bool(self.family_masks[family][class_role] & (1 << right))

        # In our fragment, A ⊓ B ⊑ C reduces to checking A ⊑ C or B ⊑ C
        # ∃r.A ⊑ B cannot follow because every axiom starts with a concept name
        if family == "conjunction_left":
            return bool((self.superclasses[left] | self.superclasses[middle]) & (1 << right))
        if family == "existential_left":
            return False
        raise ValueError(f"Unsupported family {family}")


def closure_from_owl(owl):
    """Derive query answers from a target or hypothesis saved as RDF/XML"""
    root = ET.fromstring(owl)
    require(root.tag == RDF + "RDF", "Expected RDF/XML")
    classes = tuple(sorted(node.attrib[ABOUT] for node in root.findall(OWL + "Class")))
    roles = tuple(sorted(node.attrib[ABOUT] for node in root.findall(OWL + "ObjectProperty")))
    require(len(classes) == len(set(classes)) and len(roles) == len(set(roles)), "Repeated declaration")
    require(all(not iri.startswith("http://www.w3.org/2002/07/owl#") for iri in (*classes, *roles)),
            "Built-in class and role declarations are outside the benchmark signatures")

    class_index = {name: i for i, name in enumerate(classes)}
    role_index = {name: i for i, name in enumerate(roles)}
    superclasses = [1 << i for i in range(len(classes))]
    edges = [[] for _ in classes]

    for node in root:
        if node.tag in (OWL + "Ontology", OWL + "ObjectProperty"):
            require(len(node) == 0, "Imports and property axioms are outside the archived fragment")
            continue
        require(node.tag == OWL + "Class", f"Unsupported ontology axiom {node.tag}")
        left = class_index[node.attrib[ABOUT]]
        for axiom in node:
            require(axiom.tag == RDFS + "subClassOf", f"Unsupported class axiom {axiom.tag}")
            named_classes, outgoing = parse_expression(axiom, class_index, role_index)
            superclasses[left] |= named_classes
            edges[left].extend(outgoing)
    return compute_closure(classes, roles, superclasses, edges)


def compute_closure(classes, roles, superclasses, edges):
    # if A ⊑ B, every superclass of B is also a superclass of A
    for intermediate, inherited in enumerate(superclasses):
        for left, known in enumerate(superclasses):
            if known & (1 << intermediate):
                superclasses[left] |= inherited

    # A inherits role restrictions from its superclasses
    existential_right = []
    for ancestors in superclasses:
        fillers_by_role = [0] * len(roles)
        for ancestor in class_indices(ancestors):
            for role, fillers in edges[ancestor]:
                fillers_by_role[role] |= fillers

        for fillers in fillers_by_role:
            entailed_fillers = 0
            for filler in class_indices(fillers):
                entailed_fillers |= superclasses[filler]
            existential_right.append(entailed_fillers)

    # skip A ⊑ A, A ⊓ B ⊑ A and A ⊓ B ⊑ B to match the reconstruction pool
    atomic = tuple(mask & ~(1 << i) for i, mask in enumerate(superclasses))
    conjunction_left = tuple((superclasses[i] | superclasses[j]) & ~((1 << i) | (1 << j))
                             for i, j in combinations(range(len(classes)), 2))
    family_masks = {"atomic": atomic, "conjunction_left": conjunction_left,
                    "existential_right": tuple(existential_right), "existential_left": ()}
    return OntologyClosure(classes, roles, tuple(superclasses), family_masks)


def family_sizes(signature):
    classes, roles = len(signature.classes), len(signature.roles)
    return {"atomic": classes * (classes - 1),
            "conjunction_left": classes * (classes - 1) * (classes - 2) // 2,
            "existential_right": classes * classes * roles, "existential_left": classes * classes * roles}


def pool_queries(signature, pool):
    classes, roles = signature.classes, signature.roles

    def query(family, left, middle, right, *iris):
        digest = hashlib.sha256("|".join((family, *iris)).encode("utf-8")).hexdigest()
        return digest, (family, left, middle, right)

    for left, left_iri in enumerate(classes):
        for right, right_iri in enumerate(classes):
            if left != right:
                yield query("atomic", left, -1, right, left_iri, right_iri)

        for role, role_iri in enumerate(roles):
            for right, right_iri in enumerate(classes):
                yield query("existential_right", left, role, right, left_iri, role_iri, right_iri)
                if pool == "reconstruction":
                    yield query("existential_left", role, left, right, role_iri, left_iri, right_iri)

        other_classes = (index for index in range(len(classes)) if index != left)
        for first, second in combinations(other_classes, 2):
            if pool == "scored":
                yield query("conjunction_right", left, first, second, left_iri, classes[first], classes[second])
            else:
                yield query("conjunction_left", first, second, left, classes[first], classes[second], left_iri)
