package org.possibilisticel.queries;

import com.fasterxml.jackson.annotation.JsonValue;
import org.possibilisticel.io.OntologyLoader;
import org.semanticweb.owlapi.model.IRI;
import org.semanticweb.owlapi.model.OWLOntology;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Lists all the queries for scoring or reconstruction in a fixed order */
public final class QueryPoolGenerator {
    public enum PoolKind {
        SCORED(Family.ATOMIC, Family.EXISTENTIAL_RIGHT, Family.CONJUNCTION_RIGHT),
        RECONSTRUCTION(Family.ATOMIC, Family.EXISTENTIAL_RIGHT, Family.CONJUNCTION_LEFT, Family.EXISTENTIAL_LEFT);

        final List<Family> families;

        PoolKind(Family... families) {
            this.families = List.of(families);
        }

        @JsonValue
        public String jsonName() {
            return name().toLowerCase(Locale.ROOT);
        }

        public long completeSize(long classes, long roles) {
            long atomic = classes * (classes - 1);
            long conjunction = atomic * (classes - 2) / 2;
            long existential = classes * classes * roles;
            // for each role, A and B can be any two classes, even the same one
            // both pools include A ⊑ ∃r.B, and reconstruction also includes ∃r.A ⊑ B
            return atomic + conjunction + (this == SCORED ? existential : 2 * existential);
        }
    }

    /** LEFT and RIGHT tell us which side contains the conjunction or existential */
    public enum Family {
        ATOMIC("class", "class"),
        EXISTENTIAL_RIGHT("class", "existential"),
        CONJUNCTION_RIGHT("class", "conjunction"),
        CONJUNCTION_LEFT("conjunction", "class"),
        EXISTENTIAL_LEFT("existential", "class");

        private final String jsonName = name().toLowerCase(Locale.ROOT);
        final String lhsKind;
        final String rhsKind;

        Family(String lhsKind, String rhsKind) {
            this.lhsKind = lhsKind;
            this.rhsKind = rhsKind;
        }

        public String jsonName() {
            return jsonName;
        }
    }

    private final OWLOntology ontology;
    private final String ontologyName;

    public QueryPoolGenerator(OWLOntology ontology, String ontologyName) {
        this.ontology = ontology;
        this.ontologyName = ontologyName;
    }

    public List<QueryRecord> generate(PoolKind poolKind) {
        List<String> classes = List.copyOf(OntologyLoader.classesByIri(ontology).keySet());
        List<String> properties = List.copyOf(OntologyLoader.rolesByIri(ontology).keySet());

        List<QueryRecord> result = new ArrayList<>();
        for (Family family : poolKind.families) {
            switch (family) {
                case ATOMIC -> generateAtomic(poolKind, classes, result);
                case EXISTENTIAL_RIGHT -> generateExistentialRight(poolKind, classes, properties, result);
                case CONJUNCTION_RIGHT -> generateConjunctionRight(poolKind, classes, result);
                case CONJUNCTION_LEFT -> generateConjunctionLeft(poolKind, classes, result);
                case EXISTENTIAL_LEFT -> generateExistentialLeft(poolKind, classes, properties, result);
            }
        }

        long expected = poolKind.completeSize(classes.size(), properties.size());
        if (result.size() != expected) {
            throw new IllegalStateException("Expected " + expected + " queries, generated " + result.size());
        }
        return result;
    }

    private void generateAtomic(PoolKind poolKind, List<String> classes, List<QueryRecord> output) {
        for (String left : classes) {
            for (String right : classes) {
                if (!left.equals(right)) {
                    output.add(record(poolKind, Family.ATOMIC, List.of(left), null,
                            List.of(right), null));
                }
            }
        }
    }

    private void generateExistentialRight(PoolKind poolKind, List<String> classes,
                                          List<String> properties, List<QueryRecord> output) {
        for (String left : classes) {
            for (String property : properties) {
                for (String filler : classes) {
                    output.add(record(poolKind, Family.EXISTENTIAL_RIGHT, List.of(left), null,
                            List.of(filler), property));
                }
            }
        }
    }

    private void generateConjunctionRight(PoolKind poolKind, List<String> classes, List<QueryRecord> output) {
        for (String left : classes) {
            for (int first = 0; first < classes.size(); first++) {
                String rightOne = classes.get(first);
                if (left.equals(rightOne)) {
                    continue;
                }
                for (int second = first + 1; second < classes.size(); second++) {
                    String rightTwo = classes.get(second);
                    if (!left.equals(rightTwo)) {
                        output.add(record(poolKind, Family.CONJUNCTION_RIGHT, List.of(left), null,
                                List.of(rightOne, rightTwo), null));
                    }
                }
            }
        }
    }

    private void generateConjunctionLeft(PoolKind poolKind, List<String> classes, List<QueryRecord> output) {
        for (int first = 0; first < classes.size(); first++) {
            String leftOne = classes.get(first);
            for (int second = first + 1; second < classes.size(); second++) {
                String leftTwo = classes.get(second);
                List<String> left = List.of(leftOne, leftTwo);
                for (String right : classes) {
                    if (!right.equals(leftOne) && !right.equals(leftTwo)) {
                        output.add(record(poolKind, Family.CONJUNCTION_LEFT, left, null,
                                List.of(right), null));
                    }
                }
            }
        }
    }

    private void generateExistentialLeft(PoolKind poolKind, List<String> classes,
                                         List<String> properties, List<QueryRecord> output) {
        for (String property : properties) {
            for (String filler : classes) {
                for (String right : classes) {
                    output.add(record(poolKind, Family.EXISTENTIAL_LEFT,
                            List.of(filler), property, List.of(right), null));
                }
            }
        }
    }

    private QueryRecord record(PoolKind poolKind, Family family, List<String> lhsClasses, String lhsProperty,
                               List<String> rhsClasses, String rhsProperty) {
        String id = QueryRecord.idFor(family.jsonName(), lhsClasses, lhsProperty, rhsClasses, rhsProperty);
        String prompt = poolKind == PoolKind.SCORED ? prompt(family, lhsClasses.get(0), rhsClasses, rhsProperty) : null;
        return new QueryRecord(QueryRecord.SCHEMA_VERSION, id, ontologyName, poolKind, family.jsonName(), prompt,
                family.lhsKind, lhsClasses, lhsProperty, family.rhsKind, rhsClasses, rhsProperty);
    }

    private static String prompt(Family family, String left, List<String> right, String property) {
        String statement = "Every " + shortName(left) + switch (family) {
            case ATOMIC -> " is a " + shortName(right.get(0)) + ".";
            case EXISTENTIAL_RIGHT -> " has at least one " + shortName(property)
                    + " relation to a " + shortName(right.get(0)) + ".";
            case CONJUNCTION_RIGHT -> " is both a " + shortName(right.get(0)) + " and a " + shortName(right.get(1)) + ".";
            default -> throw new IllegalArgumentException("No scoring prompt for " + family);
        };

        return "You are grading a category statement for use as an ontology axiom.\n"
                + "Use ordinary background knowledge; do not assume that an ontology file is available.\n"
                + "Statement: " + statement + "\n"
                + "Answer only Yes or No.\nAnswer:";
    }

    private static String shortName(String value) {
        String fragment = IRI.create(value).getFragment();
        if (fragment != null && !fragment.isBlank()) {
            return splitCamelCase(fragment);
        }
        int separator = Math.max(value.lastIndexOf('/'), value.lastIndexOf('#'));
        return splitCamelCase(separator >= 0 ? value.substring(separator + 1) : value);
    }

    private static String splitCamelCase(String value) {
        return value.replace('_', ' ').replaceAll("(?<=[a-z])(?=[A-Z])", " ").toLowerCase(Locale.ROOT);
    }

}
