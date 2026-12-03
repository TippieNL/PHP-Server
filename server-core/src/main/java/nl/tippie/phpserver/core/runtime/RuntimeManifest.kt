package nl.tippie.phpserver.core.runtime

import org.json.JSONObject

/**
 * Parsed `assets/runtime/manifest.json`, produced at build time by
 * `scripts/fetch_runtimes.py`. Describes which native files were packaged as
 * jniLibs and where they belong in the runtime prefix.
 */
data class RuntimeManifest(
    val arch: String,
    val abi: String,
    val contentHash: String,
    val packages: Map<String, String>,
    val components: Map<String, Component>,
    val executables: Map<String, Executable>,
    /** prefix-relative path -> packaged native lib file name */
    val links: Map<String, String>,
    val libraryPaths: List<String>,
    val dataFiles: List<String>,
    val licenses: List<String>,
) {
    data class Component(val packages: List<String>, val executables: Map<String, String>, val modules: List<String>)
    data class Executable(val path: String, val lib: String)

    fun packageVersion(name: String): String? = packages[name]?.let(::cleanVersion)

    fun hasComponent(key: String): Boolean = components.containsKey(key)

    /** Loadable PHP extensions bundled as lib/php/<name>.so (e.g. "gd"); compiled-in ones are not listed. */
    fun phpExtensions(): List<String> = components["php"]?.modules.orEmpty()
        .filter { it.startsWith("lib/php/") && it.endsWith(".so") }
        .map { it.removePrefix("lib/php/").removeSuffix(".so") }
        .sorted()

    companion object {
        fun parse(json: String): RuntimeManifest {
            val o = JSONObject(json)
            require(o.optInt("format") == 1) { "Unsupported runtime manifest format ${o.optInt("format")}" }
            val pk = o.getJSONArray("packages")
            val packages = (0 until pk.length()).associate {
                val p = pk.getJSONObject(it); p.getString("name") to p.getString("version")
            }
            val comps = o.getJSONObject("components").let { c ->
                c.keys().asSequence().associateWith { k ->
                    val v = c.getJSONObject(k)
                    Component(
                        packages = v.getJSONArray("packages").strings(),
                        executables = v.getJSONObject("executables").stringMap(),
                        modules = v.getJSONArray("modules").strings(),
                    )
                }
            }
            val exes = o.getJSONObject("executables").let { e ->
                e.keys().asSequence().associateWith { k ->
                    val v = e.getJSONObject(k); Executable(v.getString("path"), v.getString("lib"))
                }
            }
            return RuntimeManifest(
                arch = o.getString("arch"),
                abi = o.getString("abi"),
                contentHash = o.getString("contentHash"),
                packages = packages,
                components = comps,
                executables = exes,
                links = o.getJSONObject("links").stringMap(),
                libraryPaths = o.optJSONArray("libraryPaths")?.strings() ?: listOf("lib"),
                dataFiles = o.getJSONArray("dataFiles").strings(),
                licenses = o.getJSONArray("licenses").strings(),
            )
        }

        /** Debian versions carry an epoch and revision ("2:13.1.2-1") — show only upstream. */
        fun cleanVersion(v: String): String = v.substringAfter(':').substringBefore('-')

        private fun org.json.JSONArray.strings() = (0 until length()).map { getString(it) }
        private fun JSONObject.stringMap() = keys().asSequence().associateWith { getString(it) }
    }
}
