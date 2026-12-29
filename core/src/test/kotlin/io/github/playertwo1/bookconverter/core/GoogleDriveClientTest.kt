package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.provider.DriveAccountInfo
import io.github.playertwo1.bookconverter.core.provider.DriveFolder
import io.github.playertwo1.bookconverter.core.provider.DriveFolderMetadata
import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveApi
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveAuth
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveTokens
import io.github.playertwo1.bookconverter.core.provider.ProviderError
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.Base64

class GoogleDriveClientTest {
    private val server = MockWebServer().apply { start() }
    private val baseUrl = server.url("/").toString().removeSuffix("/")
    private val now = 1_800_000_000L

    private val auth = GoogleDriveAuth(
        authEndpoint = "$baseUrl/oauth2/auth",
        tokenEndpoint = "$baseUrl/oauth2/token",
        userInfoEndpoint = "$baseUrl/oauth2/userinfo",
        now = { now },
    )

    private val api = GoogleDriveApi(baseUrl = baseUrl)

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun b64url(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    private fun json(status: Int, body: String) {
        server.enqueue(MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body))
    }

    private fun kindOf(block: () -> Unit): ErrorKind = try {
        block()
        fail("esperava ProviderError")
        error("")
    } catch (e: ProviderError) {
        e.kind
    }

    @Test
    fun startGeneratesPkceAndProperAuthorizeUrl() {
        val pending = auth.start(port = 1455, clientId = "google_client_id", clientSecret = "google_secret")
        val url = pending.url.toHttpUrl()

        assertEquals("/oauth2/auth", url.encodedPath)
        assertEquals("google_client_id", url.queryParameter("client_id"))
        assertEquals("http://127.0.0.1:1455/auth/callback", url.queryParameter("redirect_uri"))
        assertEquals("code", url.queryParameter("response_type"))
        assertEquals("https://www.googleapis.com/auth/drive", url.queryParameter("scope"))
        assertEquals("offline", url.queryParameter("access_type"))
        assertEquals("consent", url.queryParameter("prompt"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals(pending.state, url.queryParameter("state"))

        val expectedChallenge = b64url(MessageDigest.getInstance("SHA-256").digest(pending.verifier.toByteArray(Charsets.US_ASCII)))
        assertEquals(expectedChallenge, url.queryParameter("code_challenge"))

        assertEquals("google_client_id", pending.clientId)
        assertEquals("google_secret", pending.clientSecret)
        assertEquals("http://127.0.0.1:1455/auth/callback", pending.redirectUri)
    }

    @Test
    fun finishExchangesCodeAndFetchesEmail() {
        val pending = auth.start(1455, "client_id_1", "secret_1")

        json(200, """{"access_token":"acc_1","refresh_token":"ref_1","expires_in":3600,"token_type":"Bearer"}""")
        json(200, """{"email":"autor@example.com","verified_email":true}""")

        val tokens = auth.finish(pending, mapOf("code" to "code_1", "state" to pending.state))

        assertEquals("client_id_1", tokens.clientId)
        assertEquals("secret_1", tokens.clientSecret)
        assertEquals("acc_1", tokens.accessToken)
        assertEquals("ref_1", tokens.refreshToken)
        assertEquals(now + 3600, tokens.expiresAt)
        assertEquals("autor@example.com", tokens.email)

        // Verify token exchange request
        val tokenReq = server.takeRequest()
        assertEquals("/oauth2/token", tokenReq.path)
        val form = tokenReq.body.readUtf8()
        assertTrue(form.contains("grant_type=authorization_code"))
        assertTrue(form.contains("client_id=client_id_1"))
        assertTrue(form.contains("client_secret=secret_1"))
        assertTrue(form.contains("code=code_1"))
        assertTrue(form.contains("code_verifier=${pending.verifier}"))
        assertTrue(form.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A1455%2Fauth%2Fcallback"))

        // Verify userInfo request
        val userReq = server.takeRequest()
        assertEquals("/oauth2/userinfo", userReq.path)
        assertEquals("Bearer acc_1", userReq.getHeader("Authorization"))

        // Verify redacted toString
        assertFalse("toString não pode expor accessToken", tokens.toString().contains("acc_1"))
        assertFalse("toString não pode expor refreshToken", tokens.toString().contains("ref_1"))
        assertFalse("toString não pode expor clientSecret", tokens.toString().contains("secret_1"))

        // Verify serialization round-trip
        val serialized = tokens.toJson()
        val restored = GoogleDriveTokens.fromJson(serialized)
        assertEquals(tokens, restored)
    }

    @Test
    fun finishHandlesOptionalEmailFailureGracefully() {
        val pending = auth.start(1455, "client_id_1", null)

        json(200, """{"access_token":"acc_2","refresh_token":"ref_2","expires_in":1800}""")
        json(403, """{"error":"forbidden"}""")

        val tokens = auth.finish(pending, mapOf("code" to "code_2", "state" to pending.state))

        assertEquals("acc_2", tokens.accessToken)
        assertEquals("ref_2", tokens.refreshToken)
        assertEquals(now + 1800, tokens.expiresAt)
        assertNull(tokens.email)
        assertNull(tokens.clientSecret)
    }

    @Test
    fun finishRejectsInvalidStateOrCallbackError() {
        val pending = auth.start(1455, "cid", null)

        assertEquals(
            ErrorKind.SIGNED_OUT,
            kindOf {
                auth.finish(pending, mapOf("code" to "c", "state" to "wrong_state"))
            },
        )
        assertEquals(
            ErrorKind.SIGNED_OUT,
            kindOf {
                auth.finish(pending, mapOf("error" to "access_denied", "state" to pending.state))
            },
        )
        assertEquals(
            ErrorKind.SIGNED_OUT,
            kindOf {
                auth.finish(pending, mapOf("state" to pending.state)) // sem code
            },
        )

        // Token endpoint returns 400
        json(400, """{"error":"invalid_grant"}""")
        assertEquals(
            ErrorKind.SIGNED_OUT,
            kindOf {
                auth.finish(pending, mapOf("code" to "c", "state" to pending.state))
            },
        )

        // Token response missing refresh_token
        json(200, """{"access_token":"a"}""")
        assertEquals(
            ErrorKind.SIGNED_OUT,
            kindOf {
                auth.finish(pending, mapOf("code" to "c", "state" to pending.state))
            },
        )
    }

    @Test
    fun refreshRotatesAccessTokenAndPreservesExistingRefreshTokenWhenOmitted() {
        val old = GoogleDriveTokens(
            clientId = "cid",
            clientSecret = "csec",
            accessToken = "old_acc",
            refreshToken = "old_ref",
            expiresAt = now - 10,
            email = "leitor@example.com",
        )
        assertTrue(old.expiresSoon(now))

        json(200, """{"access_token":"new_acc","expires_in":3600}""")

        val refreshed = auth.refresh(old)

        assertEquals("new_acc", refreshed.accessToken)
        assertEquals("old_ref", refreshed.refreshToken) // preservado
        assertEquals(now + 3600, refreshed.expiresAt)
        assertEquals("cid", refreshed.clientId)
        assertEquals("csec", refreshed.clientSecret)
        assertEquals("leitor@example.com", refreshed.email)
        assertFalse(refreshed.expiresSoon(now))

        val req = server.takeRequest()
        assertEquals("/oauth2/token", req.path)
        val body = req.body.readUtf8()
        assertTrue(body.contains("grant_type=refresh_token"))
        assertTrue(body.contains("refresh_token=old_ref"))
        assertTrue(body.contains("client_id=cid"))
        assertTrue(body.contains("client_secret=csec"))
    }

    @Test
    fun refreshUpdatesRefreshTokenWhenProvided() {
        val old = GoogleDriveTokens("cid", null, "acc", "ref_v1", now - 10)
        json(200, """{"access_token":"acc_v2","refresh_token":"ref_v2","expires_in":3600}""")

        val refreshed = auth.refresh(old)
        assertEquals("acc_v2", refreshed.accessToken)
        assertEquals("ref_v2", refreshed.refreshToken)
    }

    @Test
    fun refreshFailsOnInvalidGrant() {
        val old = GoogleDriveTokens("cid", null, "acc", "revoked_ref", now - 10)
        json(400, """{"error":"invalid_grant"}""")

        assertEquals(ErrorKind.SIGNED_OUT, kindOf { auth.refresh(old) })
    }

    @Test
    fun expiresSoonReturnsTrueWhenExpiredOrClose() {
        val tokensExpiringIn30s = GoogleDriveTokens("cid", null, "a", "r", now + 30)
        val tokensExpiringIn60s = GoogleDriveTokens("cid", null, "a", "r", now + 60)
        val tokensExpiringIn120s = GoogleDriveTokens("cid", null, "a", "r", now + 120)

        assertTrue(tokensExpiringIn30s.expiresSoon(now))
        assertTrue(tokensExpiringIn60s.expiresSoon(now))
        assertFalse(tokensExpiringIn120s.expiresSoon(now))
    }

    @Test
    fun listFoldersQueriesGoogleDriveWithCorrectFilter() {
        json(200, """{"files":[{"id":"fold_1","name":"Ebooks"},{"id":"fold_2","name":"Livros"}]}""")

        val folders = api.listFolders(accessToken = "token_test", parentId = "parent_abc")

        assertEquals(2, folders.size)
        assertEquals(DriveFolder("fold_1", "Ebooks"), folders[0])
        assertEquals(DriveFolder("fold_2", "Livros"), folders[1])

        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("Bearer token_test", req.getHeader("Authorization"))
        val url = req.requestUrl!!
        assertEquals("/drive/v3/files", url.encodedPath)
        assertEquals("mimeType='application/vnd.google-apps.folder' and trashed=false and 'parent_abc' in parents", url.queryParameter("q"))
        assertEquals("files(id, name)", url.queryParameter("fields"))
    }

    @Test
    fun createFolderPostsToDriveV3WithCorrectBody() {
        json(200, """{"id":"new_id","name":"Minhas Traduções","mimeType":"application/vnd.google-apps.folder"}""")

        val folder = api.createFolder(accessToken = "token_test", name = "Minhas Traduções", parentId = "root")

        assertEquals(DriveFolder("new_id", "Minhas Traduções"), folder)

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/drive/v3/files", req.path)
        assertEquals("Bearer token_test", req.getHeader("Authorization"))
        val body = req.body.readUtf8()
        assertTrue(body.contains(""""name":"Minhas Traduções""""))
        assertTrue(body.contains(""""mimeType":"application/vnd.google-apps.folder""""))
        assertTrue(body.contains(""""parents":["root"]"""))
    }

    @Test
    fun uploadFilePostsMultipartRelatedWithMetadataAndBinary() {
        json(200, """{"id":"file_100","name":"Dom Casmurro.epub","webViewLink":"https://drive.google.com/file/d/file_100/view"}""")

        val content = "epub-content-sample".toByteArray(Charsets.UTF_8)
        val uploaded = api.uploadFile(
            accessToken = "token_test",
            folderId = "folder_books",
            fileName = "Dom Casmurro.epub",
            mimeType = "application/epub+zip",
            bytes = content,
        )

        assertEquals(DriveUploadedFile("file_100", "Dom Casmurro.epub", "https://drive.google.com/file/d/file_100/view"), uploaded)

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        val url = req.requestUrl!!
        assertEquals("/upload/drive/v3/files", url.encodedPath)
        assertEquals("multipart", url.queryParameter("uploadType"))
        assertEquals("id,name,webViewLink", url.queryParameter("fields"))
        assertEquals("Bearer token_test", req.getHeader("Authorization"))

        val contentType = req.getHeader("Content-Type").orEmpty()
        assertTrue(contentType, contentType.startsWith("multipart/related; boundary="))

        val body = req.body.readUtf8()
        assertTrue(body.contains(""""name":"Dom Casmurro.epub""""))
        assertTrue(body.contains(""""parents":["folder_books"]"""))
        assertTrue(body.contains("Content-Type: application/epub+zip"))
        assertTrue(body.contains("epub-content-sample"))
    }

    @Test
    fun uploadFileToRootWhenFolderIdNull() {
        json(200, """{"id":"file_root_1","name":"Relatorio.pdf"}""")

        val uploaded = api.uploadFile(
            accessToken = "token_test",
            folderId = null,
            fileName = "Relatorio.pdf",
            mimeType = "application/pdf",
            bytes = "pdf-content".toByteArray(Charsets.UTF_8),
        )

        assertEquals(DriveUploadedFile("file_root_1", "Relatorio.pdf", null), uploaded)

        val req = server.takeRequest()
        val body = req.body.readUtf8()
        assertTrue(body.contains(""""name":"Relatorio.pdf""""))
        assertFalse(body.contains("parents"))
    }

    @Test
    fun uploadFileFromFileUsesMultipartUnderLimit() {
        json(200, """{"id":"file_small","name":"Pequeno.epub","webViewLink":"https://drive.google.com/file/d/file_small/view"}""")

        val tempFile = File.createTempFile("drive-small-", ".epub")
        try {
            tempFile.writeText("small-file-epub-payload")

            val uploaded = api.uploadFile(
                accessToken = "token_test",
                folderId = "folder_books",
                fileName = "Pequeno.epub",
                mimeType = "application/epub+zip",
                file = tempFile,
            )

            assertEquals(
                DriveUploadedFile("file_small", "Pequeno.epub", "https://drive.google.com/file/d/file_small/view"),
                uploaded,
            )

            val req = server.takeRequest()
            assertEquals("POST", req.method)
            val url = req.requestUrl!!
            assertEquals("/upload/drive/v3/files", url.encodedPath)
            assertEquals("multipart", url.queryParameter("uploadType"))
            assertEquals("id,name,webViewLink", url.queryParameter("fields"))
            assertEquals("Bearer token_test", req.getHeader("Authorization"))
            assertTrue(req.getHeader("Content-Type").orEmpty().startsWith("multipart/related; boundary="))

            val body = req.body.readUtf8()
            assertTrue(body.contains(""""name":"Pequeno.epub""""))
            assertTrue(body.contains(""""parents":["folder_books"]"""))
            assertTrue(body.contains("Content-Type: application/epub+zip"))
            assertTrue(body.contains("small-file-epub-payload"))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun uploadFileFromFileUsesResumableOverLimit() {
        val sessionPath = "/upload/drive/v3/files?uploadType=resumable&upload_id=session_abc"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Location", "$baseUrl$sessionPath"),
        )
        json(200, """{"id":"file_large","name":"Grande.epub","webViewLink":"https://drive.google.com/file/d/file_large/view"}""")

        val payloadSize = GoogleDriveApi.MULTIPART_UPLOAD_LIMIT_BYTES.toInt() + 1024
        val tempFile = File.createTempFile("drive-large-", ".epub")
        try {
            tempFile.outputStream().use { out ->
                val block = ByteArray(64 * 1024) { 0x42 }
                var remaining = payloadSize
                while (remaining > 0) {
                    val toWrite = minOf(remaining, block.size)
                    out.write(block, 0, toWrite)
                    remaining -= toWrite
                }
            }

            val uploaded = api.uploadFile(
                accessToken = "token_test",
                folderId = "folder_books",
                fileName = "Grande.epub",
                mimeType = "application/epub+zip",
                file = tempFile,
            )

            assertEquals(
                DriveUploadedFile("file_large", "Grande.epub", "https://drive.google.com/file/d/file_large/view"),
                uploaded,
            )

            val initReq = server.takeRequest()
            assertEquals("POST", initReq.method)
            val initUrl = initReq.requestUrl!!
            assertEquals("/upload/drive/v3/files", initUrl.encodedPath)
            assertEquals("resumable", initUrl.queryParameter("uploadType"))
            assertEquals("id,name,webViewLink", initUrl.queryParameter("fields"))
            assertEquals("Bearer token_test", initReq.getHeader("Authorization"))
            assertEquals("application/epub+zip", initReq.getHeader("X-Upload-Content-Type"))
            assertEquals(payloadSize.toString(), initReq.getHeader("X-Upload-Content-Length"))
            val initBody = initReq.body.readUtf8()
            assertTrue(initBody.contains(""""name":"Grande.epub""""))
            assertTrue(initBody.contains(""""parents":["folder_books"]"""))

            val putReq = server.takeRequest()
            assertEquals("PUT", putReq.method)
            assertEquals(sessionPath, putReq.path)
            assertEquals("application/epub+zip", putReq.getHeader("Content-Type"))
            assertEquals(payloadSize.toLong(), putReq.bodySize)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun uploadFileResumableThrowsWhenLocationHeaderMissing() {
        server.enqueue(MockResponse().setResponseCode(200))

        val payloadSize = GoogleDriveApi.MULTIPART_UPLOAD_LIMIT_BYTES.toInt() + 1
        val tempFile = File.createTempFile("drive-noloc-", ".epub")
        try {
            tempFile.writeBytes(ByteArray(payloadSize))

            assertEquals(
                ErrorKind.BAD_OUTPUT,
                kindOf {
                    api.uploadFile(
                        accessToken = "token_test",
                        folderId = null,
                        fileName = "SemLocation.epub",
                        mimeType = "application/epub+zip",
                        file = tempFile,
                    )
                },
            )
            assertEquals(1, server.requestCount)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun uploadFileResumableThrowsOnInitHttpError() {
        json(401, """{"error":{"code":401,"message":"Invalid Credentials"}}""")

        val payloadSize = GoogleDriveApi.MULTIPART_UPLOAD_LIMIT_BYTES.toInt() + 1
        val tempFile = File.createTempFile("drive-err-", ".epub")
        try {
            tempFile.writeBytes(ByteArray(payloadSize))

            assertEquals(
                ErrorKind.SIGNED_OUT,
                kindOf {
                    api.uploadFile(
                        accessToken = "bad_token",
                        folderId = null,
                        fileName = "ErroInit.epub",
                        mimeType = "application/epub+zip",
                        file = tempFile,
                    )
                },
            )
            assertEquals(1, server.requestCount)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun apiMethodsThrowProviderErrorOnUnauthorized() {
        json(401, """{"error":{"code":401,"message":"Invalid Credentials"}}""")
        assertEquals(
            ErrorKind.SIGNED_OUT,
            kindOf {
                api.listFolders("invalid_token")
            },
        )
    }

    @Test
    fun scopeDriveFileUsesLeastPrivilegeDriveFileScope() {
        assertEquals("https://www.googleapis.com/auth/drive.file", GoogleDriveAuth.SCOPE_DRIVE_FILE)
        assertEquals("https://www.googleapis.com/auth/drive.file", GoogleDriveApi.SCOPE_DRIVE_FILE)
    }

    @Test
    fun getAboutUserFetchesEmailAndDisplayName() {
        json(200, """{"user":{"emailAddress":"leitor@example.com","displayName":"Leitor Teste"}}""")

        val account = api.getAboutUser("token_about")

        assertEquals(DriveAccountInfo("leitor@example.com", "Leitor Teste"), account)
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("Bearer token_about", req.getHeader("Authorization"))
        val url = req.requestUrl!!
        assertEquals("/drive/v3/about", url.encodedPath)
        assertEquals("user(emailAddress,displayName)", url.queryParameter("fields"))
    }

    @Test
    fun getAboutUserThrowsWhenEmailMissing() {
        json(200, """{"user":{"displayName":"Sem Email"}}""")

        assertEquals(ErrorKind.BAD_OUTPUT, kindOf { api.getAboutUser("token_about") })
    }

    @Test
    fun findAppFolderQueriesByAppPropertyNeverByName() {
        json(200, """{"files":[{"id":"app_fold_1","name":"BookConverter"}]}""")

        val found = api.findAppFolder("token_find")

        assertEquals(DriveFolder("app_fold_1", "BookConverter"), found)
        val req = server.takeRequest()
        val url = req.requestUrl!!
        assertEquals("/drive/v3/files", url.encodedPath)
        val q = url.queryParameter("q").orEmpty()
        assertTrue(q.contains("appProperties has { key='bookconverterAppFolder' and value='v1' }"))
        assertTrue(q.contains("trashed=false"))
        assertFalse("Query must never match folder only by name", q.contains("name="))
    }

    @Test
    fun createAppFolderPostsBookConverterWithAppPropertiesMarker() {
        json(200, """{"id":"app_fold_new","name":"BookConverter"}""")

        val created = api.createAppFolder("token_create")

        assertEquals(DriveFolder("app_fold_new", "BookConverter"), created)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        val body = req.body.readUtf8()
        assertTrue(body.contains(""""name":"BookConverter""""))
        assertTrue(body.contains(""""mimeType":"application/vnd.google-apps.folder""""))
        assertTrue(body.contains(""""bookconverterAppFolder":"v1""""))
    }

    @Test
    fun getFolderMetadataReturnsNullOn404AndParsesMetadata() {
        json(404, """{"error":{"code":404,"message":"File not found"}}""")
        assertNull(api.getFolderMetadata("token_meta", "missing_id"))

        json(
            200,
            """{"id":"fold_1","name":"BookConverter","mimeType":"application/vnd.google-apps.folder","trashed":false,"appProperties":{"bookconverterAppFolder":"v1"}}""",
        )
        val meta = api.getFolderMetadata("token_meta", "fold_1")
        assertEquals(
            DriveFolderMetadata(
                id = "fold_1",
                name = "BookConverter",
                trashed = false,
                appMarker = "v1",
            ),
            meta,
        )
    }

    @Test
    fun ensureAppFolderReusesCachedFolderWithoutSearchingOrCreating() {
        json(
            200,
            """{"id":"cached_1","name":"BookConverter","mimeType":"application/vnd.google-apps.folder","trashed":false,"appProperties":{"bookconverterAppFolder":"v1"}}""",
        )

        val folder = api.ensureAppFolder("token_ensure", cachedFolderId = "cached_1")

        assertEquals(DriveFolder("cached_1", "BookConverter"), folder)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun ensureAppFolderFindsExistingMarkedFolderWhenCachedIsTrashed() {
        json(
            200,
            """{"id":"cached_trashed","name":"BookConverter","mimeType":"application/vnd.google-apps.folder","trashed":true,"appProperties":{"bookconverterAppFolder":"v1"}}""",
        )
        json(200, """{"files":[{"id":"existing_marked","name":"BookConverter"}]}""")

        val folder = api.ensureAppFolder("token_ensure", cachedFolderId = "cached_trashed")

        assertEquals(DriveFolder("existing_marked", "BookConverter"), folder)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun ensureAppFolderCreatesBookConverterWhenNoneExists() {
        json(200, """{"files":[]}""")
        json(200, """{"id":"created_1","name":"BookConverter"}""")

        val folder = api.ensureAppFolder("token_ensure", cachedFolderId = null)

        assertEquals(DriveFolder("created_1", "BookConverter"), folder)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun uploadFileIncludesRevisionKeyInAppProperties() {
        json(200, """{"id":"file_rev_1","name":"Duna-pt-BR.epub","webViewLink":"https://drive.google.com/file/d/file_rev_1/view"}""")

        val uploaded = api.uploadFile(
            accessToken = "token_rev",
            folderId = "folder_bc",
            fileName = "Duna-pt-BR.epub",
            mimeType = "application/epub+zip",
            bytes = "epub-bytes".toByteArray(Charsets.UTF_8),
            revisionKey = "rev_abc_123",
        )

        assertEquals("file_rev_1", uploaded.id)
        val req = server.takeRequest()
        val body = req.body.readUtf8()
        assertTrue(body.contains(""""appProperties":{"bookconverterRevisionKey":"rev_abc_123"}"""))
    }

    @Test
    fun findUploadedFileByRevisionQueriesByRevisionKeyAndFolder() {
        json(200, """{"files":[{"id":"existing_1","name":"Duna-pt-BR.epub","webViewLink":"https://drive.google.com/file/d/existing_1/view"}]}""")

        val found = api.findUploadedFileByRevision(
            accessToken = "token_find_rev",
            folderId = "folder_bc",
            revisionKey = "rev_abc_123",
        )

        assertEquals(
            DriveUploadedFile("existing_1", "Duna-pt-BR.epub", "https://drive.google.com/file/d/existing_1/view"),
            found,
        )
        val req = server.takeRequest()
        val url = req.requestUrl!!
        val q = url.queryParameter("q").orEmpty()
        assertTrue(q.contains("appProperties has { key='bookconverterRevisionKey' and value='rev_abc_123' }"))
        assertTrue(q.contains("trashed=false"))
        assertTrue(q.contains("'folder_bc' in parents"))

        json(200, """{"files":[]}""")
        assertNull(api.findUploadedFileByRevision("token_find_rev", "folder_bc", "rev_missing"))
    }

    @Test
    fun classifyApiErrorDistinguishes401Quota403Permission403404And429And5xx() {
        json(401, """{"error":{"code":401,"message":"Invalid Credentials"}}""")
        assertEquals(ErrorKind.SIGNED_OUT, kindOf { api.listFolders("t") })

        json(403, """{"error":{"errors":[{"reason":"userRateLimitExceeded"}]}}""")
        assertEquals(ErrorKind.RATE_LIMIT, kindOf { api.listFolders("t") })

        json(403, """{"error":{"errors":[{"reason":"insufficientPermissions"}]}}""")
        assertEquals(ErrorKind.SIGNED_OUT, kindOf { api.listFolders("t") })

        json(404, """{"error":{"code":404,"message":"File not found"}}""")
        assertEquals(ErrorKind.OTHER, kindOf { api.listFolders("t") })

        json(429, """{"error":{"code":429,"message":"Too many requests"}}""")
        assertEquals(ErrorKind.RATE_LIMIT, kindOf { api.listFolders("t") })

        json(503, """{"error":{"code":503,"message":"Backend Error"}}""")
        assertEquals(ErrorKind.SERVER, kindOf { api.listFolders("t") })
    }
}
