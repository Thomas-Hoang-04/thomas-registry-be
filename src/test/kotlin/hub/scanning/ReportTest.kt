package hub.scanning

import kotlin.test.Test
import kotlin.test.assertEquals

private const val REPORT =
    """{"SchemaVersion":2,"ArtifactName":"registry:5000/team/app@sha256:3333","Results":[
    {"Target":"registry:5000/team/app@sha256:3333 (alpine 3.10.9)","Class":"os-pkgs","Type":"alpine","Vulnerabilities":[
        {"VulnerabilityID":"CVE-2021-36159","PkgName":"apk-tools","InstalledVersion":"2.10.6-r0","FixedVersion":"2.10.7-r0",
            "Status":"fixed","Severity":"CRITICAL","Title":"libfetch: an out of boundary read","Description":"libfetch before 2021-07-26",
            "PrimaryURL":"https://avd.aquasec.com/nvd/cve-2021-36159","PublishedDate":"2021-08-03T14:15:08.233Z",
            "CVSS":{"nvd":{"V2Vector":"AV:N/AC:L/Au:N/C:P/I:N/A:P","V2Score":6.4,
                    "V3Vector":"CVSS:3.1/AV:N/AC:L/PR:N/UI:N/S:U/C:H/I:N/A:H","V3Score":9.1},
                "redhat":{"V3Vector":"CVSS:3.1/AV:N/AC:H/PR:N/UI:N/S:U/C:H/I:N/A:H","V3Score":7.4}}}]},
    {"Target":"Node.js","Class":"lang-pkgs","Type":"node-pkg","Vulnerabilities":[
        {"VulnerabilityID":"CVE-2022-25883","PkgName":"semver","PkgPath":"app/node_modules/semver/package.json",
            "InstalledVersion":"7.3.7","Severity":"HIGH","Status":"affected"},
        {"VulnerabilityID":"CVE-2022-25883","PkgName":"semver","PkgPath":"usr/lib/node_modules/npm/node_modules/semver/package.json",
            "InstalledVersion":"7.3.7","Severity":"HIGH","Status":"affected"}]},
    {"Target":"usr/bin/tool","Class":"lang-pkgs","Type":"gobinary","Vulnerabilities":[
        {"VulnerabilityID":"CVE-2024-24790","PkgName":"stdlib","InstalledVersion":"v1.22.1","Severity":"UNKNOWN"}]},
    {"Target":"registry:5000/team/app@sha256:3333","Class":"secret","Secrets":[
        {"RuleID":"aws-secret-access-key","Category":"AWS","Severity":"CRITICAL","Title":"AWS Secret Access Key",
            "StartLine":12,"EndLine":12,"Match":"AWS_SECRET_ACCESS_KEY=****************"}]}]}"""

class ReportTest {
    private val found = findings(REPORT)

    @Test
    fun `an OS package keeps its details and the highest score any source gives`() {
        val expected =
            Finding(
                id = "CVE-2021-36159",
                pkg = "apk-tools",
                installed = "2.10.6-r0",
                path = "",
                severity = "critical",
                fixed = "2.10.7-r0",
                status = "fixed",
                title = "libfetch: an out of boundary read",
                description = "libfetch before 2021-07-26",
                url = "https://avd.aquasec.com/nvd/cve-2021-36159",
                publishedAt = "2021-08-03T14:15:08Z",
                cvssScore = 9.1,
                cvssVector = "CVSS:3.1/AV:N/AC:L/PR:N/UI:N/S:U/C:H/I:N/A:H",
            )
        assertEquals(expected, found.first())
    }

    @Test
    fun `each copy of a package is a finding, with the file it was found in`() {
        val paths = listOf("app/node_modules/semver/package.json", "usr/lib/node_modules/npm/node_modules/semver/package.json")
        assertEquals(paths, found.filter { it.pkg == "semver" }.map { it.path })
        assertEquals(Finding("CVE-2024-24790", "stdlib", "v1.22.1", "usr/bin/tool", "low"), found.single { it.pkg == "stdlib" })
    }

    @Test
    fun `a secret in the image config is a finding, without its value`() {
        val secret = Finding("aws-secret-access-key", "AWS", "", "config.json", "critical", title = "AWS Secret Access Key")
        assertEquals(secret, found.last())
    }

    @Test
    fun `a clean image has no findings`() {
        assertEquals(emptyList(), findings("""{"SchemaVersion":2,"Results":[{"Target":"alpine","Class":"os-pkgs","Type":"alpine"}]}"""))
        assertEquals(emptyList(), findings("""{"SchemaVersion":2}"""))
    }
}
