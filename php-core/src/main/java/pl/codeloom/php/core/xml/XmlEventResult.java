package pl.codeloom.php.core.xml;

import java.util.List;

/**
 * What an event parse ended with: the first error (null if none), where the parser stood (line, column, byte index),
 * the events it raised before the first fatal error, and the length of the decoded text and where the first error was raised (-1 if none).
 */
public record XmlEventResult(LibxmlError error, int line, int byteIndex, int column, List<XmlEvent> events, int length,
        int errorAt) {
}
