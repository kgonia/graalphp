package pl.codeloom.php.b1.api;

import pl.codeloom.php.b1.runtime.B1Snapshot;

/**
 * An immutable image of a {@link PhpContext}'s data ({@link PhpContext#snapshot}): its globals (superglobals included),
 * static properties and static variables, constants, included files and what the code set in the builtins (ini_set(),
 * error_reporting(), the timezone, ...). Pure data only: objects and PHP references are refused when it is taken.
 * Function and class definitions are not data: a restored context has only those its code links again (from the
 * engine's code cache, so linking is cheap). The list of included files is data, so include_once and require_once of a
 * file the snapshot's request included do not run it again.
 *
 * <p>Any context of the engine that took it can be restored from it, any number of times and from any thread; no
 * context sees another's writes.
 */
public final class PhpContextSnapshot {
    final PhpEngine engine;
    final B1Snapshot image;

    PhpContextSnapshot(PhpEngine engine, B1Snapshot image) {
        this.engine = engine;
        this.image = image;
    }
}
