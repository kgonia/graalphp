package pl.codeloom.php.core.xml;

import java.util.List;

/**
 * One event of an ext/xml parse. {@code at} is where the parser stood (a character offset in the decoded text) when
 * it raised the event: an event at the very end of the data so far is held back until more arrives, as libxml2's push
 * parser holds back a tag or text it cannot yet tell the end of.
 *
 * @param node       the element (START, END)
 * @param attributes a START's attributes as written, xmlns declarations included: each {name, value}
 * @param text       TEXT's data, COMMENT's text, PI's target
 * @param data       PI's data
 * @param raw        the markup as written (START, END; null for the end of an empty-element tag)
 */
public record XmlEvent(int kind, XmlNode node, List<String[]> attributes, String text, String data, String raw, int at) {
    public static final int START = 0;
    public static final int END = 1;
    public static final int TEXT = 2;
    public static final int COMMENT = 3;
    public static final int PI = 4;
}
