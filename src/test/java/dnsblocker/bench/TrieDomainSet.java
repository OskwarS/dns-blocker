package dnsblocker.bench;

import dnsblocker.blocklist.DomainSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Drzewo etykiet czytanych od końca: com → example → ads. Tylko do porównania z {@code HashDomainSet}.
 * Pudło zwykle kończy się po jednej lub dwóch etykietach.
 */
final class TrieDomainSet implements DomainSet {
    private static final class Node {
        /** Null w liściach, których jest najwięcej, żeby nie płacić za puste mapy. */
        private Map<String, Node> children;
        private boolean blocked;
    }

    private final Node root = new Node();
    private final int size;

    TrieDomainSet(Set<String> domains) {
        domains.forEach(this::add);
        size = domains.size();
    }

    private void add(String domain) {
        Node node = root;
        for (String label : labels(domain).reversed()) {
            if (node.children == null) {
                node.children = new HashMap<>(2);
            }
            node = node.children.computeIfAbsent(label, unused -> new Node());
        }
        node.blocked = true;
    }

    @Override
    public boolean containsDomainOrParent(String name) {
        if (name.indexOf('\\') != -1) {
            return containsLabels(labels(name));
        }
        // Zwykła nazwa: szukamy kropek od końca, bez budowania listy etykiet.
        Node node = root;
        int end = name.length();
        while (end > 0) {
            int dot = name.lastIndexOf('.', end - 1);
            node = node.children == null ? null : node.children.get(name.substring(dot + 1, end));
            if (node == null) {
                return false;
            }
            if (node.blocked) {
                return true;
            }
            end = dot;
        }
        return false;
    }

    private boolean containsLabels(List<String> labels) {
        Node node = root;
        for (String label : labels.reversed()) {
            node = node.children == null ? null : node.children.get(label);
            if (node == null) {
                return false;
            }
            if (node.blocked) {
                return true;
            }
        }
        return false;
    }

    private static List<String> labels(String name) {
        List<String> labels = new ArrayList<>();
        String rest = name;
        while (!rest.isEmpty()) {
            String parent = DomainSet.parentOf(rest);
            labels.add(parent.isEmpty() ? rest : rest.substring(0, rest.length() - parent.length() - 1));
            rest = parent;
        }
        return labels;
    }

    @Override
    public int size() {
        return size;
    }
}
