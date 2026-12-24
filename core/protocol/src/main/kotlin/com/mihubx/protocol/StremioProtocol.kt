package com.mihubx.protocol

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A deliberately small, forward-compatible view of the Stremio manifest. */
data class AddonManifest(
    val id: String,
    val name: String,
    val version: String,
    val description: String?,
    val types: Set<String>,
    val idPrefixes: Set<String>,
    val resources: List<ManifestResource>,
    val catalogs: List<ManifestCatalog>,
    val configurable: Boolean,
    val configurationRequired: Boolean,
    val config: List<ManifestConfigField>,
) {
    fun supports(resource: String, type: String, contentId: String? = null): Boolean {
        val declaration = resources.firstOrNull { it.name == resource } ?: return false
        val declaredTypes = declaration.types ?: types
        if (type !in declaredTypes) return false
        val prefixes = declaration.idPrefixes ?: idPrefixes
        return contentId == null || prefixes.isEmpty() || prefixes.any(contentId::startsWith)
    }
}

data class ManifestResource(
    val name: String,
    val types: Set<String>? = null,
    val idPrefixes: Set<String>? = null,
)

data class ManifestCatalog(
    val id: String,
    val type: String,
    val name: String,
    val extra: List<CatalogExtra>,
)

data class CatalogExtra(val name: String, val required: Boolean)

data class ManifestConfigField(
    val key: String,
    val type: String,
    val title: String,
    val required: Boolean,
    val defaultValue: String?,
    val options: List<String>,
)

data class AddonStream(
    val name: String? = null,
    val title: String? = null,
    val description: String? = null,
    val url: String? = null,
    val infoHash: String? = null,
    val sources: List<String> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val externalUrl: String? = null,
    val subtitles: List<AddonSubtitle> = emptyList(),
    val behaviorHints: JsonObject? = null,
)

data class AddonSubtitle(
    val id: String,
    val url: String,
    val lang: String,
    val label: String? = null,
)

sealed class ManifestParseResult {
    data class Valid(val manifest: AddonManifest) : ManifestParseResult()
    data class Invalid(val reason: String) : ManifestParseResult()
}

object ManifestParser {
    fun parse(json: String): ManifestParseResult {
        return try {
            val root = JsonParser.parseString(json).asJsonObject
            val id = root.string("id") ?: return invalid("Manifest is missing a string id")
            val name = root.string("name") ?: return invalid("Manifest is missing a string name")
            val version = root.string("version") ?: return invalid("Manifest is missing a string version")
            val types = root.stringSet("types")
            val resources = root.array("resources")?.mapNotNull(::parseResource).orEmpty()
            if (types.isEmpty()) return invalid("Manifest has no supported content types")
            if (resources.isEmpty()) return invalid("Manifest has no valid resources")
            val catalogs = root.array("catalogs")?.mapNotNull(::parseCatalog).orEmpty()
            val hints = root.getAsJsonObject("behaviorHints")
            ManifestParseResult.Valid(
                AddonManifest(
                    id = id,
                    name = name,
                    version = version,
                    description = root.string("description"),
                    types = types,
                    idPrefixes = root.stringSet("idPrefixes"),
                    resources = resources,
                    catalogs = catalogs,
                    configurable = hints?.get("configurable")?.asBooleanOrNull() ?: false,
                    configurationRequired = hints?.get("configurationRequired")?.asBooleanOrNull() ?: false,
                    config = root.array("config")?.mapNotNull(::parseConfigField)?.take(64).orEmpty(),
                ),
            )
        } catch (_: Exception) {
            invalid("Manifest is not valid JSON or does not match the expected structure")
        }
    }

    private fun parseConfigField(element: JsonElement): ManifestConfigField? {
        if (!element.isJsonObject) return null
        val obj = element.asJsonObject
        val key = obj.string("key")?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]{1,80}")) } ?: return null
        val type = obj.string("type")?.lowercase() ?: return null
        if (type !in setOf("text", "number", "password", "checkbox", "select")) return null
        val options = obj.array("options")?.mapNotNull { option ->
            option.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.take(160)
        }?.take(100).orEmpty()
        if (type == "select" && options.isEmpty()) return null
        return ManifestConfigField(
            key = key,
            type = type,
            title = obj.string("title")?.take(120) ?: key,
            required = obj.get("required")?.asBooleanOrNull() ?: false,
            defaultValue = obj.string("default")?.take(4_096),
            options = options,
        )
    }

    private fun parseResource(element: JsonElement): ManifestResource? = when {
        element.isJsonPrimitive -> ManifestResource(element.asString)
        element.isJsonObject -> element.asJsonObject.let { obj ->
            val name = obj.string("name") ?: return null
            ManifestResource(name, obj.stringSetOrNull("types"), obj.stringSetOrNull("idPrefixes"))
        }
        else -> null
    }

    private fun parseCatalog(element: JsonElement): ManifestCatalog? {
        if (!element.isJsonObject) return null
        val obj = element.asJsonObject
        val id = obj.string("id") ?: return null
        val type = obj.string("type") ?: return null
        val name = obj.string("name") ?: id
        val extra = obj.array("extra")?.mapNotNull { e ->
            when {
                e.isJsonPrimitive -> CatalogExtra(e.asString, false)
                e.isJsonObject -> e.asJsonObject.string("name")?.let {
                    CatalogExtra(it, e.asJsonObject.get("isRequired")?.asBooleanOrNull() ?: false)
                }
                else -> null
            }
        }.orEmpty()
        return ManifestCatalog(id, type, name, extra)
    }

    private fun JsonObject.string(name: String): String? = get(name)?.takeIf {
        it.isJsonPrimitive && it.asJsonPrimitive.isString
    }?.asString?.takeIf(String::isNotBlank)

    private fun JsonObject.stringSet(name: String): Set<String> = stringSetOrNull(name).orEmpty()

    private fun JsonObject.stringSetOrNull(name: String): Set<String>? {
        val value = get(name) ?: return null
        if (!value.isJsonArray) return emptySet()
        return value.asJsonArray.mapNotNull { item ->
            item.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        }.toSet()
    }

    private fun JsonObject.array(name: String): JsonArray? = get(name)?.takeIf(JsonElement::isJsonArray)?.asJsonArray

    private fun JsonElement.asBooleanOrNull(): Boolean? =
        if (isJsonPrimitive && asJsonPrimitive.isBoolean) asBoolean else null

    private fun invalid(message: String) = ManifestParseResult.Invalid(message)
}

/** Builds protocol paths while preserving configured path prefixes, e.g. /u/token/manifest.json. */
object StremioRoutes {
    fun manifestUrl(rawUrl: String): HttpUrl? = rawUrl.trim().toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty()
    }

    fun configurePageUrl(rawManifestUrl: String): HttpUrl? {
        val manifest = manifestUrl(rawManifestUrl) ?: return null
        val builder = manifest.newBuilder()
        if (manifest.pathSegments.lastOrNull() == "manifest.json") builder.removePathSegment(manifest.pathSize - 1)
        return builder.addPathSegment("configure").build()
    }

    /** Builds the standard Stremio per-user config path, without putting config values in query strings. */
    fun configuredManifestUrl(
        rawManifestUrl: String,
        fields: List<ManifestConfigField>,
        values: Map<String, String>,
    ): HttpUrl? {
        val manifest = manifestUrl(rawManifestUrl) ?: return null
        if (fields.isEmpty()) return null
        val config = JsonObject()
        fields.forEach { field ->
            val value = values[field.key].orEmpty().take(4_096)
            if (field.required && value.isBlank()) return null
            when (field.type) {
                "checkbox" -> if (value in setOf("on", "true", "checked")) config.addProperty(field.key, "on")
                "select" -> if (value.isNotBlank()) {
                    if (value !in field.options) return null
                    config.addProperty(field.key, value)
                }
                else -> if (value.isNotBlank()) config.addProperty(field.key, value)
            }
        }
        if (config.entrySet().isEmpty()) return null
        val configPath = config.toString()
        if (configPath.length > 8_192) return null

        val builder = manifest.newBuilder()
        if (manifest.pathSegments.lastOrNull() == "manifest.json") builder.removePathSegment(manifest.pathSize - 1)
        // Replace an existing configuration segment when reconfiguring an add-on installed by MiHubX.
        val current = builder.build()
        val finalSegment = current.pathSegments.lastOrNull()
        val isExistingConfig = finalSegment?.let { segment ->
            runCatching { JsonParser.parseString(segment).isJsonObject }.getOrDefault(false)
        } == true
        if (isExistingConfig && current.pathSize > 0) builder.removePathSegment(current.pathSize - 1)
        return builder.addPathSegment(configPath).addPathSegment("manifest.json").build()
    }

    fun resourceUrl(rawManifestUrl: String, resource: String, type: String, id: String): HttpUrl? {
        val manifest = manifestUrl(rawManifestUrl) ?: return null
        if (resource !in setOf("catalog", "meta", "stream", "subtitles")) return null
        if (type.isBlank() || id.isBlank()) return null
        val builder = manifest.newBuilder()
        if (manifest.pathSegments.lastOrNull() == "manifest.json") builder.removePathSegment(manifest.pathSize - 1)
        builder.addPathSegment(resource)
            .addPathSegment(type)
            .addPathSegment(id + ".json")
        return builder.build()
    }

    /** Stremio extra arguments are a final route segment; values are URL encoded by OkHttp. */
    fun catalogUrl(manifestUrl: String, type: String, catalogId: String, extra: Map<String, String>): HttpUrl? {
        val manifest = manifestUrl(manifestUrl) ?: return null
        val builder = manifest.newBuilder()
        if (manifest.pathSegments.lastOrNull() == "manifest.json") builder.removePathSegment(manifest.pathSize - 1)
        val encodedExtra = if (extra.isEmpty()) "" else "/" + extra.entries.joinToString("&") { (key, value) ->
            "${encodePathSegment(key)}=${encodePathSegment(value)}"
        }
        builder.addEncodedPathSegments(
            "catalog/${encodePathSegment(type)}/${encodePathSegment(catalogId)}$encodedExtra.json",
        )
        return builder.build()
    }

    private fun encodePathSegment(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
}

object StremioResponseParser {
    fun meta(json: String): JsonObject? = runCatching {
        val root = JsonParser.parseString(json).asJsonObject
        root.getAsJsonObject("meta") ?: root
    }.getOrNull()

    fun streams(json: String): List<AddonStream> = parseArray(json, "streams") { obj ->
        AddonStream(
            name = obj.string("name"),
            title = obj.string("title"),
            description = obj.string("description"),
            url = obj.string("url"),
            infoHash = obj.string("infoHash"),
            sources = obj.getAsJsonArray("sources")?.mapNotNull { if (it.isJsonPrimitive) it.asString else null }?.take(80).orEmpty(),
            headers = obj.getAsJsonObject("headers")?.entrySet()?.mapNotNull { (name, value) ->
                if (value.isJsonPrimitive && value.asJsonPrimitive.isString && name.length in 1..100) {
                    name to value.asString.take(4_096)
                } else null
            }?.toMap().orEmpty(),
            externalUrl = obj.string("externalUrl")?.take(2_048),
            subtitles = obj.getAsJsonArray("subtitles")?.mapNotNull { item ->
                if (!item.isJsonObject) return@mapNotNull null
                val sub = item.asJsonObject
                val subUrl = sub.string("url") ?: return@mapNotNull null
                AddonSubtitle(
                    id = sub.string("id") ?: subUrl,
                    url = subUrl,
                    lang = sub.string("lang") ?: "und",
                    label = sub.string("label"),
                )
            }.orEmpty(),
            behaviorHints = obj.getAsJsonObject("behaviorHints"),
        )
    }

    fun subtitles(json: String): List<AddonSubtitle> = parseArray(json, "subtitles") { obj ->
        val url = obj.string("url") ?: return@parseArray null
        AddonSubtitle(
            id = obj.string("id") ?: url,
            url = url,
            lang = obj.string("lang") ?: "und",
            label = obj.string("label"),
        )
    }.filterNotNull()

    fun metas(json: String): List<JsonObject> = parseArray(json, "metas") { it }

    private fun <T> parseArray(json: String, key: String, mapper: (JsonObject) -> T?): List<T> = try {
        val root = JsonParser.parseString(json).asJsonObject
        root.getAsJsonArray(key)?.mapNotNull { item -> item.takeIf(JsonElement::isJsonObject)?.asJsonObject?.let(mapper) }.orEmpty()
    } catch (_: Exception) {
        emptyList()
    }

    private fun JsonObject.string(key: String): String? = get(key)?.takeIf {
        it.isJsonPrimitive && it.asJsonPrimitive.isString
    }?.asString?.takeIf(String::isNotBlank)
}
