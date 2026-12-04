package pl.codeloom.php.core.xml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A DOCTYPE node (DOMDocumentType): the root name, the external identifiers and the internal subset. The internal
 * subset is kept as its markup declarations (each one whitespace-normalized, in source order), which is what
 * libxml2 writes back between {@code [\n} and {@code \n]}, plus the general internal entities the parser expands.
 *
 * <p>TODO(XML-2): DOMDocumentType::$entities / $notations as named node maps, ATTLIST defaults (LIBXML_DTDATTR),
 * ID attributes for getElementById, external subset loading (LIBXML_DTDLOAD through {@link LibxmlState}'s loader).
 */
public final class XmlDoctype extends XmlNode {
    /** The PUBLIC identifier, or null. */
    public String publicId;
    /** The SYSTEM identifier, or null. */
    public String systemId;
    /** The internal subset's markup declarations and comments as written back by the serializer. */
    public final List<String> declarations = new ArrayList<>();
    /** General internal entities: name to replacement text (character references already resolved). */
    public final Map<String, String> entities = new LinkedHashMap<>();
    /** General external (SYSTEM / PUBLIC) entity names: never fetched by the Java backend (no XXE). */
    public final List<String> externalEntities = new ArrayList<>();

    XmlDoctype(XmlDoc doc, String name, String publicId, String systemId) {
        super(DOCTYPE, doc);
        this.name = name;
        this.localName = name;
        this.publicId = publicId;
        this.systemId = systemId;
    }

    @Override
    public XmlNode copy(XmlDoc target, boolean deep) {
        XmlDoctype c = new XmlDoctype(target, name, publicId, systemId);
        c.declarations.addAll(declarations);
        c.entities.putAll(entities);
        c.externalEntities.addAll(externalEntities);
        return c;
    }
}
