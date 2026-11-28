package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.payload

/**
 * Whose syncs to refuse, and whose to take on a tie -- the desktop's
 * `Roster`, `credits_of`, `same_person` and `whose`.
 *
 * Applied to DOCUMENTS rather than to sources: one contributor's syncs on a
 * database are not the database, and the lists go on meaning what they said
 * when the person posts to a different one. A skip drops the document
 * outright; a pick wins a tie in quality and nothing more, so a name on it can
 * never put a line-timed document over a word-timed one. A skip beats a pick
 * where a document credits one of each.
 */
data class Person(val name: String, val id: String = "")

/** One credited name, as it is compared: case, spacing and a leading @ are noise. */
fun whose(name: String?): String =
    Regex("\\s+").replace((name ?: "").trim().trimStart('@'), " ").lowercase()

/** Whether two credits are one person: the id decides wherever both have one. */
fun samePerson(a: Person, b: Person): Boolean {
    val one = a.id.trim().lowercase()
    val two = b.id.trim().lowercase()
    if (one.isNotEmpty() && two.isNotEmpty()) return one == two
    val left = whose(a.name)
    return left.isNotEmpty() && left == whose(b.name)
}

/** People out of one credit slot, however many it turns out to hold. */
private fun peopleOf(slot: JsonElement?): List<Person> = when (slot) {
    null, JsonNull -> emptyList()
    is JsonArray -> slot.flatMap { peopleOf(it) }
    is JsonObject -> {
        val name = ((slot["username"] ?: slot["name"]) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val id = ((slot["id"] ?: slot["userId"]) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (name.isEmpty() && id.isEmpty()) emptyList() else listOf(Person(name, id))
    }
    is JsonPrimitive -> slot.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { listOf(Person(it)) } ?: emptyList()
}

/** Everybody a document credits with its TIMING, best claim first -- not the songwriters. */
fun creditsOf(body: JsonObject?): List<Person> {
    val doc = payload(body)
    val meta = doc["TTMLUploadMetadata"] as? JsonObject
    val out = mutableListOf<Person>()
    for (slot in listOf(meta?.get("Maker"), meta?.get("Uploader"), doc["_maker"], doc["SyncedBy"])) {
        for (one in peopleOf(slot)) if (out.none { samePerson(one, it) }) out.add(one)
    }
    return out
}

/** A comma-separated list as typed in the settings -- commas, because a username can hold a space. */
fun personList(raw: String): List<Person> {
    // The desktop's own shape, [{"name": …, "id": …}], as a settings copy
    // brings it: names alone cannot hold a name with a comma in it, and the
    // id is what matches a person anyway.
    if (raw.trimStart().startsWith("[")) return runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(raw) as kotlinx.serialization.json.JsonArray
    }.getOrNull().orEmpty().mapNotNull { e ->
        when (e) {
            is JsonObject -> Person(e.textOf("name"), e.textOf("id")).takeIf { it.name.isNotBlank() || it.id.isNotBlank() }
            is kotlinx.serialization.json.JsonPrimitive -> e.content.trim().takeIf { it.isNotEmpty() }?.let { Person(it) }
            else -> null
        }
    }
    return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.map { Person(it) }
}

/** [raw] with [name] added, in whichever of the two shapes it is kept in. */
fun addPerson(raw: String, name: String): String {
    if (name.isBlank()) return raw
    if (raw.trimStart().startsWith("[")) {
        val rows = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(raw) as kotlinx.serialization.json.JsonArray }
            .getOrNull().orEmpty()
        return kotlinx.serialization.json.JsonArray(rows + kotlinx.serialization.json.buildJsonObject {
            put("name", kotlinx.serialization.json.JsonPrimitive(name)) }).toString()
    }
    return listOf(raw, name).filter { it.isNotBlank() }.joinToString(", ")
}

class PeopleRoster(skip: String, pick: String) : Roster {
    private val skipPeople = personList(skip)
    private val pickPeople = personList(pick).filter { p -> skipPeople.none { samePerson(p, it) } }

    val empty get() = skipPeople.isEmpty() && pickPeople.isEmpty()

    override fun blocks(who: String) = skipPeople.any { samePerson(Person(who), it) }
    override fun likes(who: String) = !blocks(who) && pickPeople.any { samePerson(Person(who), it) }

    /** Whether this document is somebody's the reader has refused. */
    override fun refuses(body: JsonObject?): Boolean =
        skipPeople.isNotEmpty() && creditsOf(body).any { c -> skipPeople.any { samePerson(c, it) } }

    /** Whether this document is somebody's the reader asked for by name. */
    override fun prefers(body: JsonObject?): Boolean =
        pickPeople.isNotEmpty() && !refuses(body) &&
            creditsOf(body).any { c -> pickPeople.any { samePerson(c, it) } }

    /** The lists as one string, to key a stored answer by; empty when there are none. */
    override fun key(): String = if (empty) "" else
        "-" + skipPeople.map { whose(it.name) }.sorted().joinToString(",") +
            "+" + pickPeople.map { whose(it.name) }.sorted().joinToString(",")
}

/** Whether [raw] names [p] -- the desktop's `on_people`, for "Stop preferring". */
fun hasPerson(raw: String, p: Person): Boolean = personList(raw).any { samePerson(it, p) }

/** [raw] without [p], kept in the shape it came in. */
fun dropPerson(raw: String, p: Person): String {
    if (raw.trimStart().startsWith("[")) {
        val rows = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(raw) as JsonArray }.getOrNull().orEmpty()
        return JsonArray(rows.filterNot { e ->
            val q = when (e) {
                is JsonObject -> Person(e.textOf("name"), e.textOf("id"))
                is JsonPrimitive -> Person(e.content.trim())
                else -> return@filterNot false
            }
            samePerson(q, p)
        }).toString()
    }
    return personList(raw).filterNot { samePerson(it, p) }.joinToString(", ") { it.name }
}
