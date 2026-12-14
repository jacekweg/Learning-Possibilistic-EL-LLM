package org.possibilisticel.queries;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.possibilisticel.io.ArtifactFiles;
import org.possibilisticel.queries.QueryPoolGenerator.Family;
import org.possibilisticel.queries.QueryPoolGenerator.PoolKind;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLClass;
import org.semanticweb.owlapi.model.OWLClassExpression;
import org.semanticweb.owlapi.model.OWLDataFactory;
import org.semanticweb.owlapi.model.OWLSubClassOfAxiom;

import java.util.Collections;
import java.util.List;

/** A query keeps its ID across pools, only the scoring pool includes a prompt */
public record QueryRecord(
        @JsonProperty("schema_version") int schemaVersion,
        @JsonProperty("axiom_id") String axiomId,
        String dataset,
        @JsonProperty("pool_kind") PoolKind poolKind,
        String family,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @JsonProperty("rendered_prompt") String renderedPrompt,
        @JsonProperty("lhs_kind") String lhsKind,
        @JsonProperty("lhs_class_iris") List<String> lhsClassIris,
        @JsonProperty("lhs_property_iri") String lhsPropertyIri,
        @JsonProperty("rhs_kind") String rhsKind,
        @JsonProperty("rhs_class_iris") List<String> rhsClassIris,
        @JsonProperty("rhs_property_iri") String rhsPropertyIri) {

    public static final int SCHEMA_VERSION = 4;

    public QueryRecord {
        lhsClassIris = List.copyOf(lhsClassIris);
        rhsClassIris = List.copyOf(rhsClassIris);
    }

    public void validate() {
        if (schemaVersion != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported query schema version " + schemaVersion);
        }
        requireText(axiomId, "axiom_id");
        requireText(dataset, "dataset");
        if (poolKind == null) {
            throw new IllegalArgumentException("Missing pool_kind");
        }
        requireText(family, "family");

        if (poolKind == PoolKind.SCORED) {
            requireText(renderedPrompt, "rendered_prompt");
        } else if (renderedPrompt != null) {
            throw new IllegalArgumentException("Reconstruction queries must not have a prompt");
        }

        validateStructure();
        if (!axiomId.equals(idFor(family, lhsClassIris, lhsPropertyIri, rhsClassIris, rhsPropertyIri))) {
            throw new IllegalArgumentException("Query structure does not match axiom_id " + axiomId);
        }
    }

    private void validateStructure() {
        Family shape = Family.valueOf(family.toUpperCase(java.util.Locale.ROOT));
        if (!family.equals(shape.jsonName()) || !poolKind.families.contains(shape)) {
            throw new IllegalArgumentException("Family " + family + " is invalid for " + poolKind.jsonName());
        }
        if (!shape.lhsKind.equals(lhsKind) || !shape.rhsKind.equals(rhsKind)) {
            throw new IllegalArgumentException("Family " + family + " requires lhs_kind=" + shape.lhsKind
                    + " and rhs_kind=" + shape.rhsKind);
        }

        validateExpression("lhs", lhsKind, lhsClassIris, lhsPropertyIri);
        validateExpression("rhs", rhsKind, rhsClassIris, rhsPropertyIri);

        // only queries with a role can use the same class on both sides
        if (lhsPropertyIri == null && rhsPropertyIri == null && !Collections.disjoint(lhsClassIris, rhsClassIris)) {
            throw new IllegalArgumentException("Classes must be distinct for " + family);
        }
    }

    public OWLSubClassOfAxiom toAxiom(OWLDataFactory dataFactory) {
        return dataFactory.getOWLSubClassOfAxiom(
                expression(dataFactory, lhsKind, lhsClassIris, lhsPropertyIri),
                expression(dataFactory, rhsKind, rhsClassIris, rhsPropertyIri));
    }

    /** Hashes the family and the IRIs on both sides, listing each role before its filler */
    static String idFor(String family, List<String> lhsClasses, String lhsProperty,
                        List<String> rhsClasses, String rhsProperty) {
        return ArtifactFiles.sha256(family + "|" + canonicalSide(lhsClasses, lhsProperty)
                + "|" + canonicalSide(rhsClasses, rhsProperty));
    }

    private static String canonicalSide(List<String> classes, String property) {
        String names = String.join("|", classes);
        return property == null ? names : property + "|" + names;
    }

    private static OWLClassExpression expression(OWLDataFactory dataFactory, String kind,
                                                 List<String> classIris, String propertyIri) {
        OWLClass first = dataFactory.getOWLClass(IRI.create(classIris.get(0)));
        return switch (kind) {
            case "class" -> first;
            case "conjunction" -> dataFactory.getOWLObjectIntersectionOf(
                    first, dataFactory.getOWLClass(IRI.create(classIris.get(1))));
            case "existential" -> dataFactory.getOWLObjectSomeValuesFrom(
                    dataFactory.getOWLObjectProperty(IRI.create(propertyIri)), first);
            default -> throw new IllegalArgumentException("Unknown expression kind '" + kind + "'");
        };
    }

    private static void validateExpression(String side, String kind, List<String> classIris, String propertyIri) {
        if (kind.equals("conjunction")) {
            if (classIris.size() != 2 || classIris.get(0).compareTo(classIris.get(1)) >= 0) {
                throw new IllegalArgumentException(side + " conjunction must contain exactly two IRIs in strict order");
            }
        } else {
            if (classIris.size() != 1) {
                throw new IllegalArgumentException(side + " expression needs exactly one class IRI");
            }
            requireText(classIris.get(0), side + "_class_iris[0]");
        }

        if (kind.equals("existential")) {
            requireText(propertyIri, side + "_property_iri");
        } else if (propertyIri != null) {
            throw new IllegalArgumentException(side + " " + kind + " must not have a property IRI");
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing " + field);
        }
    }
}
