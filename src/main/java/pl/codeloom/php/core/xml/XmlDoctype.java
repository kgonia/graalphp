package pl.codeloom.php.core.xml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A DOCTYPE node (DOMDocumentType): the root name, the external identifiers and the internal subset. The internal
 * subset is kept as its canonical markup declarations, which libxml2 writes back between {@code [\n} and {@code \n]},
 * plus the declared entities, notations, DTD ID attributes and default attributes used by the parser, XPath {@code id()}
 * and {@link DomCore}.
 */
public final class XmlDoctype extends XmlNode {
    /** One ATTLIST attribute declaration. */
    public record AttrDecl(String element, String name, String attrType, String defaultMode, String defaultValue) {
    }

    /** One NOTATION declaration. */
    public record NotationDecl(String name, String publicId, String systemId) {
    }

    /** The PUBLIC identifier, or null. */
    public String publicId;
    /** The SYSTEM identifier, or null. */
    public String systemId;
    /** The internal subset's markup declarations and comments as written back by the serializer. */
    public final List<String> declarations = new ArrayList<>();
    /** General internal entities: name to replacement text (character references resolved). */
    public final Map<String, String> entities = new LinkedHashMap<>();
    /** Parameter entities (%name;): name to replacement text. */
    public final Map<String, String> parameterEntities = new LinkedHashMap<>();
    /** General external (SYSTEM / PUBLIC) entity names to [publicId, systemId]. */
    public final Map<String, String[]> externalEntityIds = new LinkedHashMap<>();
    /** General external (SYSTEM / PUBLIC) entity names in declaration order. */
    public final List<String> externalEntities = new ArrayList<>();
    /** Parameter external entity names to [publicId, systemId]. */
    public final Map<String, String[]> externalParameterEntities = new LinkedHashMap<>();
    /** Declared NOTATIONs by name. */
    public final Map<String, NotationDecl> notations = new LinkedHashMap<>();
    /** Declared ATTLIST attributes per element name (first declaration wins per XML 1.0 3.3). */
    public final Map<String, Map<String, AttrDecl>> attrDecls = new LinkedHashMap<>();

    XmlDoctype(XmlDoc doc, String name, String publicId, String systemId) {
        super(DOCTYPE, doc);
        this.name = name;
        this.localName = name;
        this.publicId = publicId;
        this.systemId = systemId;
    }

    /** Records an attribute declaration unless already declared on {@code element}. */
    public void recordAttrDecl(AttrDecl decl) {
        Map<String, AttrDecl> perElem = attrDecls.computeIfAbsent(decl.element(), k -> new LinkedHashMap<>());
        perElem.putIfAbsent(decl.name(), decl);
    }

    /** Whether DTD ATTLIST declares {@code attrName} on {@code elementName} as type {@code ID}. */
    public boolean isIdAttribute(String elementName, String attrName) {
        Map<String, AttrDecl> perElem = attrDecls.get(elementName);
        if (perElem == null) {
            return false;
        }
        AttrDecl d = perElem.get(attrName);
        return d != null && "ID".equals(d.attrType());
    }

    /** The DTD default attribute value for {@code (elementName, attrName)}, or null when none (#IMPLIED / #REQUIRED). */
    public String defaultAttributeValue(String elementName, String attrName) {
        Map<String, AttrDecl> perElem = attrDecls.get(elementName);
        if (perElem == null) {
            return null;
        }
        AttrDecl d = perElem.get(attrName);
        return d == null ? null : d.defaultValue();
    }

    /** All DTD attribute declarations for {@code elementName}, in declaration order. */
    public Iterable<AttrDecl> attributeDeclsFor(String elementName) {
        Map<String, AttrDecl> perElem = attrDecls.get(elementName);
        return perElem == null ? List.of() : perElem.values();
    }

    /** The internal subset serialized as DOMDocumentType::$internalSubset (without surrounding brackets), or null. */
    public String internalSubset() {
        if (declarations.isEmpty() && notations.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (NotationDecl n : notations.values()) {
            sb.append(formatNotation(n)).append('\n');
        }
        for (String d : declarations) {
            sb.append(d);
            if (!d.startsWith("<!--") && !d.startsWith("<?")) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    /** libxml2's xmlDumpNotationDecl formatting (note trailing space before '>'). */
    public static String formatNotation(NotationDecl n) {
        StringBuilder sb = new StringBuilder("<!NOTATION ").append(n.name());
        if (n.publicId() != null) {
            sb.append(" PUBLIC ").append(quoteLiteral(n.publicId()));
            if (n.systemId() != null) {
                sb.append(' ').append(quoteLiteral(n.systemId()));
            }
        } else if (n.systemId() != null) {
            sb.append(" SYSTEM ").append(quoteLiteral(n.systemId()));
        }
        sb.append(" >");
        return sb.toString();
    }

    static String quoteLiteral(String s) {
        if (s.indexOf('"') >= 0 && s.indexOf('\'') < 0) {
            return "'" + s + "'";
        }
        return "\"" + s.replace("\"", "&quot;") + "\"";
    }

    @Override
    public XmlNode copy(XmlDoc target, boolean deep) {
        XmlDoctype c = new XmlDoctype(target, name, publicId, systemId);
        c.declarations.addAll(declarations);
        c.entities.putAll(entities);
        c.parameterEntities.putAll(parameterEntities);
        c.externalEntityIds.putAll(externalEntityIds);
        c.externalEntities.addAll(externalEntities);
        c.externalParameterEntities.putAll(externalParameterEntities);
        c.notations.putAll(notations);
        for (Map.Entry<String, Map<String, AttrDecl>> e : attrDecls.entrySet()) {
            c.attrDecls.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
        }
        return c;
    }
}
