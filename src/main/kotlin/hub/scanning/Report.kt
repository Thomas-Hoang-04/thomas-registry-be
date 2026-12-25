package hub.scanning

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.temporal.ChronoUnit

private const val LANGUAGE_PACKAGES = "lang-pkgs"
private const val IMAGE_CONFIG = "config.json"
private const val LOWEST = "low"
private val SEVERITIES = setOf("critical", "high", "medium", LOWEST)
private val json = Json { ignoreUnknownKeys = true }

@Serializable
private data class Report(
    @SerialName("Results") val results: List<Result> = emptyList(),
)

@Serializable
private data class Result(
    @SerialName("Target") val target: String,
    @SerialName("Class") val kind: String = "",
    @SerialName("Vulnerabilities") val vulnerabilities: List<Vulnerability> = emptyList(),
    @SerialName("Secrets") val secrets: List<Secret> = emptyList(),
)

@Serializable
private data class Vulnerability(
    @SerialName("VulnerabilityID") val id: String,
    @SerialName("PkgName") val pkg: String,
    @SerialName("InstalledVersion") val installed: String = "",
    @SerialName("PkgPath") val path: String = "",
    @SerialName("Severity") val severity: String = "",
    @SerialName("FixedVersion") val fixed: String? = null,
    @SerialName("Status") val status: String? = null,
    @SerialName("Title") val title: String? = null,
    @SerialName("Description") val description: String? = null,
    @SerialName("PrimaryURL") val url: String? = null,
    @SerialName("PublishedDate") val published: String? = null,
    @SerialName("CVSS") val cvss: Map<String, Cvss> = emptyMap(),
)

@Serializable
private data class Cvss(
    @SerialName("V2Score") val v2: Double = 0.0,
    @SerialName("V2Vector") val v2Vector: String = "",
    @SerialName("V3Score") val v3: Double = 0.0,
    @SerialName("V3Vector") val v3Vector: String = "",
    @SerialName("V40Score") val v4: Double = 0.0,
    @SerialName("V40Vector") val v4Vector: String = "",
)

@Serializable
private data class Secret(
    @SerialName("RuleID") val rule: String,
    @SerialName("Category") val category: String,
    @SerialName("Severity") val severity: String = "",
    @SerialName("Title") val title: String? = null,
)

data class Finding(
    val id: String,
    val pkg: String,
    val installed: String,
    val path: String,
    val severity: String,
    val fixed: String? = null,
    val status: String? = null,
    val title: String? = null,
    val description: String? = null,
    val url: String? = null,
    val publishedAt: String? = null,
    val cvssScore: Double? = null,
    val cvssVector: String? = null,
)

fun findings(report: String): List<Finding> =
    json.decodeFromString<Report>(report).results.flatMap { result ->
        result.vulnerabilities.map { finding(it, result) } + result.secrets.map(::finding)
    }

private fun finding(
    found: Vulnerability,
    result: Result,
): Finding {
    val worst =
        found.cvss.values
            .flatMap { listOf(it.v4 to it.v4Vector, it.v3 to it.v3Vector, it.v2 to it.v2Vector) }
            .filter { (score) -> score > 0 }
            .maxByOrNull { (score) -> score }
    return Finding(
        id = found.id,
        pkg = found.pkg,
        installed = found.installed,
        path = found.path.ifEmpty { if (result.kind == LANGUAGE_PACKAGES) result.target else "" },
        severity = severity(found.severity),
        fixed = found.fixed,
        status = found.status,
        title = found.title,
        description = found.description,
        url = found.url,
        publishedAt = found.published?.let { Instant.parse(it).truncatedTo(ChronoUnit.SECONDS).toString() },
        cvssScore = worst?.first,
        cvssVector = worst?.second,
    )
}

private fun finding(secret: Secret) =
    Finding(
        id = secret.rule,
        pkg = secret.category,
        installed = "",
        path = IMAGE_CONFIG,
        severity = severity(secret.severity),
        title = secret.title,
    )

private fun severity(trivy: String) = trivy.lowercase().takeIf { it in SEVERITIES } ?: LOWEST
