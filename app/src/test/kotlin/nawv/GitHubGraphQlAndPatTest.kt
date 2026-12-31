package nawv

import android.app.AlarmManager
import nawv.data.model.GitHubPatTokenType
import nawv.data.model.GitHubRepoRef
import nawv.ui.GitHubReleaseClient
import nawv.ui.TrackedRepoUpdateScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GitHubGraphQlAndPatTest {

    @Test
    fun `builds parameterized GraphQL query and parses batch response`() {
        val refs = listOf(
            GitHubRepoRef("4rpan", "nawv"),
            GitHubRepoRef("acme", "secret-app")
        )
        val (query, vars) = GitHubReleaseClient.buildBatchReleaseGraphQlQuery(refs)
        assertTrue(query.contains("\$o0: String!"))
        assertTrue(query.contains("\$n1: String!"))
        assertEquals("4rpan", vars.getString("o0"))
        assertEquals("secret-app", vars.getString("n1"))

        val sampleJson = """
            {
              "data": {
                "viewer": { "login": "octocat", "name": "The Octocat" },
                "rateLimit": { "limit": 5000, "remaining": 4999, "resetAt": "2026-12-31T00:00:00Z" },
                "r0": {
                  "name": "nawv",
                  "owner": { "login": "4rpan" },
                  "isPrivate": false,
                  "latestRelease": {
                    "tagName": "v2.0.0",
                    "name": "Release 2.0",
                    "publishedAt": "2026-12-30T12:00:00Z",
                    "url": "https://github.com/4rpan/nawv/releases/tag/v2.0.0",
                    "releaseAssets": {
                      "nodes": [
                        {
                          "name": "nawv-arm64-v8a.apk",
                          "downloadUrl": "https://github.com/4rpan/nawv/releases/download/v2.0.0/nawv-arm64-v8a.apk",
                          "size": 102400,
                          "contentType": "application/vnd.android.package-archive"
                        }
                      ]
                    }
                  }
                },
                "r1": {
                  "name": "secret-app",
                  "owner": { "login": "acme" },
                  "isPrivate": true,
                  "latestRelease": {
                    "tagName": "v1.2.0",
                    "name": "v1.2.0",
                    "publishedAt": "2026-12-30T14:00:00Z",
                    "url": "https://github.com/acme/secret-app/releases/tag/v1.2.0",
                    "releaseAssets": {
                      "nodes": [
                        {
                          "name": "secret-app-release.apk",
                          "downloadUrl": "https://github.com/acme/secret-app/releases/download/v1.2.0/secret-app-release.apk",
                          "size": 204800,
                          "contentType": "application/vnd.android.package-archive"
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val result = GitHubReleaseClient.parseBatchReleaseGraphQlJson(
            refs = refs,
            jsonBody = sampleJson,
            supportedAbis = listOf("arm64-v8a")
        )
        assertEquals("octocat", result.account?.username)
        assertEquals("The Octocat", result.account?.displayName)
        assertEquals(4999, result.rateLimit?.remaining)
        assertEquals(5000, result.rateLimit?.limit)
        assertFalse(result.releasesByKey["4rpan/nawv"]?.isPrivate ?: true)
        assertTrue(result.releasesByKey["acme/secret-app"]?.isPrivate ?: false)
        assertEquals("v1.2.0", result.releasesByKey["acme/secret-app"]?.tagName)
    }

    @Test
    fun `parses REST asset apiUrl and privacy flag`() {
        val json = """
            {
              "tag_name": "v3.0.0",
              "name": "v3.0.0",
              "published_at": "2026-12-30T15:00:00Z",
              "html_url": "https://github.com/acme/private/releases/tag/v3.0.0",
              "assets": [
                {
                  "name": "app-release.apk",
                  "browser_download_url": "https://github.com/acme/private/releases/download/v3.0.0/app-release.apk",
                  "url": "https://api.github.com/repos/acme/private/releases/assets/987654",
                  "size": 500000,
                  "content_type": "application/vnd.android.package-archive"
                }
              ]
            }
        """.trimIndent()

        val parsed = GitHubReleaseClient.parseLatestReleaseJson(
            ref = GitHubRepoRef("acme", "private"),
            jsonBody = json,
            isPrivate = true
        )
        assertTrue(parsed.isPrivate)
        assertEquals(
            "https://api.github.com/repos/acme/private/releases/assets/987654",
            parsed.assets.first().apiUrl
        )
    }

    @Test
    fun `scheduler uses 15-minute interval when PAT is configured and PAT URLs are valid https`() {
        assertEquals(AlarmManager.INTERVAL_FIFTEEN_MINUTES, TrackedRepoUpdateScheduler.INTERVAL_PAT_MS)
        assertTrue(GitHubPatTokenType.FINE_GRAINED.createUrl.startsWith("https://github.com/settings/"))
        assertTrue(GitHubPatTokenType.CLASSIC.createUrl.startsWith("https://github.com/settings/"))
    }
}
