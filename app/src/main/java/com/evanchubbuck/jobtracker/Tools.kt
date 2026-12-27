package com.evanchubbuck.jobtracker

import android.content.Context
import android.graphics.Bitmap
import androidx.annotation.DrawableRes
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Pictures come from scripts/tool_art.py. [key] is what gets saved, so never rename one. */
internal enum class ToolArt(val key: String, val label: String, @param:DrawableRes val image: Int, vararg val words: String) {
    TOOLBOX("toolbox", "Toolbox", R.drawable.tool_toolbox, "toolbox", "tool box", "tool bag"),
    HAMMER("hammer", "Hammer", R.drawable.tool_hammer, "hammer", "mallet"),
    DRILL("drill", "Drill", R.drawable.tool_drill, "drill", "impact", "driver"),
    SCREWDRIVER("screwdriver", "Screwdriver", R.drawable.tool_screwdriver, "screwdriver", "screw driver"),
    WRENCH("wrench", "Wrench", R.drawable.tool_wrench, "wrench", "socket", "ratchet"),
    PLIERS("pliers", "Pliers", R.drawable.tool_pliers, "plier", "cutters", "snips", "clamp"),
    TAPE("tape_measure", "Tape measure", R.drawable.tool_tape_measure, "tape", "measure"),
    LEVEL("level", "Level", R.drawable.tool_level, "level", "laser"),
    KNIFE("utility_knife", "Utility knife", R.drawable.tool_utility_knife, "knife", "box cutter"),
    CIRCULAR_SAW("circular_saw", "Circular saw", R.drawable.tool_circular_saw, "circular saw", "skil saw", "skilsaw", "skill saw"),
    MITER_SAW("miter_saw", "Miter saw", R.drawable.tool_miter_saw, "miter", "mitre", "chop saw", "table saw"),
    HAND_SAW("hand_saw", "Hand saw", R.drawable.tool_hand_saw, "saw"),
    NAIL_GUN("nail_gun", "Nail gun", R.drawable.tool_nail_gun, "nail gun", "nailer", "stapler", "staple gun"),
    GRINDER("grinder", "Grinder", R.drawable.tool_grinder, "grinder"),
    SANDER("sander", "Sander", R.drawable.tool_sander, "sander"),
    LADDER("ladder", "Ladder", R.drawable.tool_ladder, "ladder", "scaffold"),
    SHOVEL("shovel", "Shovel", R.drawable.tool_shovel, "shovel", "spade", "rake", "digger"),
    WHEELBARROW("wheelbarrow", "Wheelbarrow", R.drawable.tool_wheelbarrow, "wheelbarrow", "wheel barrow", "dolly", "cart"),
    PAINT("paint_roller", "Paint roller", R.drawable.tool_paint_roller, "paint", "roller", "brush"),
    BUCKET("bucket", "Bucket", R.drawable.tool_bucket, "bucket", "pail"),
    GENERATOR("generator", "Generator", R.drawable.tool_generator, "generator"),
    COMPRESSOR("compressor", "Compressor", R.drawable.tool_compressor, "compressor"),
    VACUUM("vacuum", "Shop vac", R.drawable.tool_vacuum, "vac"),
    CORD("extension_cord", "Extension cord", R.drawable.tool_extension_cord, "cord", "hose", "cable"),
    LIGHT("work_light", "Work light", R.drawable.tool_work_light, "light", "lamp");

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key } ?: TOOLBOX

        /** The picture whose word is the longest match in [name], so "circular saw" beats "saw". */
        fun guess(name: String): ToolArt = entries.flatMap { art -> art.words.map { it to art } }
            .filter { (word, _) -> name.contains(word, ignoreCase = true) }
            .maxByOrNull { (word, _) -> word.length }?.second ?: TOOLBOX
    }
}

internal enum class PlaceKind(val key: String, val label: String, @param:DrawableRes val image: Int) {
    HOUSE("house", "House", R.drawable.place_house),
    STORAGE("storage", "Storage unit", R.drawable.place_storage),
    VEHICLE("vehicle", "Vehicle", R.drawable.place_vehicle),
    JOBSITE("jobsite", "Jobsite", R.drawable.place_jobsite),
    OTHER("other", "Other", R.drawable.place_other);

    companion object { fun of(key: String) = entries.firstOrNull { it.key == key } ?: OTHER }
}

internal data class ToolPlace(val id: String = UUID.randomUUID().toString(), val name: String = "", val kind: String = PlaceKind.HOUSE.key)

/** Where a tool was, and when it got there. The name is kept because the place may be deleted later. */
internal data class ToolStop(val placeId: String, val placeName: String, val at: Long)

/**
 * [stops] is newest first; the first one is where the tool is now.
 * [photo] is a file name in [ToolStore.photoDir], shown instead of [art] unless it's blank.
 */
internal data class Tool(
    val id: String = UUID.randomUUID().toString(), val name: String = "", val description: String = "",
    val art: String = ToolArt.TOOLBOX.key, val stops: List<ToolStop> = emptyList(),
    val photo: String = ""
) {
    val placeId: String get() = stops.firstOrNull()?.placeId.orEmpty()

    fun movedTo(place: ToolPlace, now: Long = System.currentTimeMillis()): Tool =
        if (place.id == placeId) this else copy(stops = (listOf(ToolStop(place.id, place.name, now)) + stops).take(MAX_STOPS))

    companion object { const val MAX_STOPS = 20 }
}

internal data class ToolData(val places: List<ToolPlace>, val tools: List<Tool>)

/** Jobs already in the app count as jobsites. They are never saved as places, so they always match the job list. */
internal fun jobPlaceId(jobId: String) = "job:$jobId"
internal fun Job.toToolPlace() = ToolPlace(jobPlaceId(id), label, PlaceKind.JOBSITE.key)

/** Places a tool can go: the user's own first, then unfinished jobs with the active one on top. */
internal fun movablePlaces(places: List<ToolPlace>, jobs: List<Job>): List<ToolPlace> = places +
    jobs.filter { it.state != Job.COMPLETED }.sortedWith(compareBy({ it.state != Job.ACTIVE }, { it.priority })).map { it.toToolPlace() }

/** [movablePlaces] plus any finished or deleted job that still holds tools, so no tool can drop out of sight. */
internal fun allPlaces(places: List<ToolPlace>, jobs: List<Job>, tools: List<Tool>): List<ToolPlace> {
    val current = movablePlaces(places, jobs)
    val known = current.map { it.id }.toSet()
    return current + tools.filter { it.placeId !in known }.distinctBy { it.placeId }.map { tool ->
        val job = jobs.firstOrNull { jobPlaceId(it.id) == tool.placeId }
        if (job != null) job.toToolPlace().copy(name = "${job.label} (completed)")
        else ToolPlace(tool.placeId, tool.stops.firstOrNull()?.placeName.orEmpty().ifBlank { "Unknown place" },
            if (tool.placeId.startsWith("job:")) PlaceKind.JOBSITE.key else PlaceKind.OTHER.key)
    }
}

/** Tools live in their own file, so jobs, phone sync, QR codes and PDFs are unchanged. */
internal class ToolStore(context: Context) {
    private val prefs = context.getSharedPreferences("job_tools", Context.MODE_PRIVATE)

    fun load(): ToolData {
        val raw = prefs.getString("data", null) ?: return starter()
        return runCatching { JSONObject(raw).toToolData() }.getOrElse {
            // Never let a damaged file be overwritten without keeping a copy.
            prefs.edit().putString("data_unreadable", raw).commit()
            starter()
        }
    }

    fun save(data: ToolData): Boolean = prefs.edit().putString("data", data.toJson().toString()).commit()

    val photoDir = File(context.filesDir, "tool_photos")

    /** Turns a camera or gallery copy into a small upright photo, removes the copy, and returns the new file's name. */
    fun adoptPhoto(path: String): String? {
        val target = File(photoDir.apply { mkdirs() }, "${UUID.randomUUID()}.jpg")
        return try {
            val full = checkNotNull(sampledBitmap(path))
            val scale = minOf(1f, 1000f / maxOf(full.width, full.height))
            val small = Bitmap.createScaledBitmap(full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true)
            target.outputStream().use { check(small.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
            target.name
        } catch (_: Exception) {
            target.delete()
            null
        } finally { File(path).delete() }
    }

    /** Deletes photos no tool uses. Skipped if a damaged file was set aside, because it may still name them. */
    fun cleanPhotos(used: Set<String>) {
        if (!prefs.contains("data_unreadable")) photoDir.listFiles()?.filter { it.name !in used }?.forEach { it.delete() }
    }

    /** Fixed ids, so the starting places stay the same until the first save. */
    private fun starter() = ToolData(listOf(
        ToolPlace("house", "House", PlaceKind.HOUSE.key),
        ToolPlace("storage", "Storage unit", PlaceKind.STORAGE.key),
        ToolPlace("truck", "Truck", PlaceKind.VEHICLE.key)), emptyList())
}

internal fun ToolData.toJson() = JSONObject().put("version", 1)
    .put("places", JSONArray().apply {
        places.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("kind", it.kind)) }
    }).put("tools", JSONArray().apply { tools.forEach { put(it.toJson()) } })

internal fun Tool.toJson() = JSONObject().put("id", id).put("name", name).put("description", description).put("art", art).put("photo", photo)
    .put("stops", JSONArray().apply {
        stops.forEach { put(JSONObject().put("placeId", it.placeId).put("placeName", it.placeName).put("at", it.at)) }
    })

internal fun JSONObject.toTool() = Tool(getString("id"), optString("name"), optString("description"), optString("art"),
    getJSONArray("stops").objects().map { ToolStop(it.getString("placeId"), it.optString("placeName"), it.optLong("at")) },
    optString("photo"))

private fun JSONObject.toToolData() = ToolData(
    getJSONArray("places").objects().map { ToolPlace(it.getString("id"), it.optString("name"), it.optString("kind")) },
    getJSONArray("tools").objects().map { it.toTool() })

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
