package ikken.shared

/** Input size limits, the same for the HTTP API and MCP. A request over the first is answered `413`. */
const val MAX_REQUEST_BODY_BYTES = 1024 * 1024

/** Names of saved queries, folders, connections, tokens and users, and the message of a dashboard change. */
const val MAX_NAME_LENGTH = 200

/** The SQL of a saved query and of an Explore run; a dashboard document is bounded by the request body. */
const val MAX_SQL_LENGTH = 100_000

const val MAX_RUN_ID_LENGTH = 64

/** Domain knowledge (markdown) of the instance and of one connection, in characters. */
const val MAX_KNOWLEDGE_LENGTH = 32 * 1024

const val MAX_URL_LENGTH = 2000

/**
 * The PNG of a shared panel, decoded (ADR 0034): what fits, base64 in a JSON body, under [MAX_REQUEST_BODY_BYTES] with
 * room for the rest of the request.
 */
const val MAX_SHARE_IMAGE_BYTES = 720 * 1024

/** The largest width and height, in pixels, of the PNG of a shared panel (ADR 0034). */
const val MAX_SHARE_IMAGE_SIDE = 4096

/** `context.last_error` of the Explore chat: the message of a failed run. */
const val MAX_CHAT_ERROR_LENGTH = 10_000

/** Rows of one page of the logs list (contract 08 §3); the next page continues from a keyset cursor. */
const val LOG_PAGE_SIZE = 200

/** A query of the logs page; far shorter than [MAX_SQL_LENGTH], which is for whole statements. */
const val MAX_LOG_QUERY_LENGTH = 4_000

/** A raw SQL condition of the logs page: a boolean expression, not a statement. */
const val MAX_LOG_WHERE_LENGTH = 10_000

/**
 * How far a page may step over rows that share one instant, when the source declares no row id column. Past this
 * the search stops and says the source needs one (contract 08 §3).
 */
const val MAX_LOG_SKIP = 10_000

/** Columns a search may tick values of at once (contract 08 §3c). */
const val MAX_LOG_FACETS = 20

/** Values ticked in one column; also how many values of a column the facet lists, the most frequent first. */
const val MAX_LOG_FACET_VALUES = 100

/** Keys of one attribute column the query box is offered, the most frequent first (contract 08 §3d). */
const val MAX_LOG_ATTRIBUTE_KEYS = 200

/** Rows of the range the attribute keys are read from: the first ones the database finds, not all of them. */
const val LOG_ATTRIBUTE_KEY_SAMPLE = 10_000
