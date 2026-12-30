package ikken.server

import io.paoloconte.kotenv.Kotenv
import kotlinx.io.files.Path

/** Looks a setting up by name. */
typealias Environment = (String) -> String?

/**
 * Process environment variables first, then the `.env` file of [directory] when there is one (contract 00 §5).
 * A malformed `.env` fails the startup.
 */
fun loadEnvironment(directory: Path = Path(".")): Environment =
    Kotenv.builder().directory(directory).ignoreIfMissing().build()::get
