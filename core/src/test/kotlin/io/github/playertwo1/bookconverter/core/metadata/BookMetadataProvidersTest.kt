package io.github.playertwo1.bookconverter.core.metadata

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class BookMetadataProvidersTest {

    private fun fixture(name: String): String = requireNotNull(javaClass.getResource("/metadata/$name")) { "Fixture missing: $name" }.readText()

    private fun fastClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    @Test
    fun openLibraryWorkIsbnAndEditionFieldsRemainAvailableOnlyForReview() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setBody(fixture("openlibrary_search.json")))
            val provider = OpenLibraryMetadataProvider(
                baseUrl = server.url("/").toString(),
                client = fastClient(),
                rateLimiter = MetadataRateLimiter(0L),
            )
            val isbn = "9780441172719"
            val result = BookMetadataAggregator(listOf(provider)).search(BookMetadataQuery(isbn = isbn, title = "Dune"))
            assertNull(result.confirmedEditionForAutoApply(isbn))
            val review = result.candidates.single()
            assertEquals("Chilton Books", review.displayPublisher)
            assertEquals("1965", review.displayYear)
            assertEquals("en", review.value(MetadataField.LANGUAGE))

            val confirmed = SourceBookCandidate(
                source = MetadataSource.HARDCOVER,
                isbn = isbn,
                title = "Dune",
                author = "Frank Herbert",
            )
            val combined = result.copy(
                candidates = BookMetadataAggregator.mergeCandidates(
                    (result.sourceResults.single() as SourceSearchResult.Success).candidates + confirmed,
                ),
            )
            val edition = checkNotNull(combined.confirmedEditionForAutoApply(isbn))
            assertNull(edition.displayPublisher)
            assertNull(edition.displayYear)
            assertNull(edition.value(MetadataField.LANGUAGE))
            assertEquals(review.displayPublisher, combined.candidates.single { it != edition }.displayPublisher)
        }
    }

    @Test
    fun userAgentIncludesAppVersionAndRepoWithoutPersonalEmail() {
        val ua = MetadataUserAgent.forApp("1.0.3")
        assertEquals("Bookconverter-Android/1.0.3 (https://github.com/playertwo1/bookconverter-android)", ua)
        assertFalse("User-Agent must never contain an email address", ua.contains("@"))
    }

    @Test
    fun openLibraryIsbnEndpointMustReturnAnEditionWithTheRequestedIsbn() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"key":"/books/OL1M","title":"Dune","publishers":["Example"]}"""))
            server.enqueue(MockResponse().setBody("""{"key":"/works/OL1W","title":"Dune","isbn_13":["9780441172719"]}"""))
            val provider = OpenLibraryMetadataProvider(
                baseUrl = server.url("/").toString(),
                client = fastClient(),
                rateLimiter = MetadataRateLimiter(0L),
            )
            val isbn = "9780441172719"
            repeat(2) {
                val result = BookMetadataAggregator(listOf(provider)).search(BookMetadataQuery(isbn = isbn))
                assertNull(result.confirmedEditionForAutoApply(isbn))
                assertEquals("Dune", result.candidates.single().displayTitle)
            }
        }
    }

    @Test
    fun openLibraryIsbnFetchesEditionWorkAndAuthorRespectingRateLimitAndNormalizingFreeTextEntities() = runBlocking {
        val waits = mutableListOf<Long>()
        var fakeNow = 10_000L
        val limiter = MetadataRateLimiter(
            minIntervalMs = 1000L,
            clockMs = { fakeNow },
            sleepFn = { ms ->
                waits += ms
                fakeNow += ms
            },
        )

        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("openlibrary_isbn.json")))
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("openlibrary_work.json")))
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("openlibrary_author.json")))

            val provider = OpenLibraryMetadataProvider(
                appVersion = "1.0.3",
                baseUrl = server.url("/").toString(),
                client = fastClient(),
                rateLimiter = limiter,
            )
            val res = provider.search(BookMetadataQuery(isbn = "978-0-441-17271-9"))
            assertTrue(res is SourceSearchResult.Success)
            val c = (res as SourceSearchResult.Success).candidates.single()

            assertEquals("Dune", c.title)
            assertEquals("Frank Herbert", c.author)
            assertEquals("9780441172719", c.isbn)
            assertFalse(c.editionFieldsUnverified)
            assertEquals("Ace Books", c.publisher)
            assertEquals("1990", c.publishedDate)
            assertEquals("en", c.language)
            assertEquals("/works/OL893415W", c.openLibraryKey)
            assertNull("Open Library must not emit unreliable seriesPosition", c.seriesPosition)
            assertTrue((c.summary?.length ?: 0) <= 400)
            assertTrue(c.summary!!.endsWith("."))

            // Noisy subject_people / subject_places are normalized, deduplicated (accent/case-insensitive),
            // generic noise ("Fictitious characters", "Imaginary places") dropped, and flagged as free text.
            assertEquals(listOf("Paul Atreides", "Lady Jéssica", "Duncan Idaho"), c.characters.map { it.name })
            assertTrue(c.characters.all { it.source == MetadataSource.OPEN_LIBRARY && it.fromFreeText })
            assertEquals(listOf("Arrakis", "Caladan"), c.places.map { it.name })
            assertTrue(c.places.all { it.source == MetadataSource.OPEN_LIBRARY && it.fromFreeText })

            // 3 sequential calls at the same clock tick trigger two 1000ms waits (1 req/s)
            assertEquals(listOf(1000L, 1000L), waits)

            val req1 = server.takeRequest()
            assertEquals("/isbn/9780441172719.json", req1.path)
            assertEquals(MetadataUserAgent.forApp("1.0.3"), req1.getHeader("User-Agent"))
            assertEquals("/works/OL893415W.json", server.takeRequest().path)
            assertEquals("/authors/OL79034A.json", server.takeRequest().path)
        }
    }

    @Test
    fun openLibraryTitleAuthorSearchParsesCandidates() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("openlibrary_search.json")))
            val provider = OpenLibraryMetadataProvider(
                appVersion = "1.0.3",
                baseUrl = server.url("/").toString(),
                client = fastClient(),
                rateLimiter = MetadataRateLimiter(0L),
            )
            val res = provider.search(BookMetadataQuery(title = "Dune", author = "Frank Herbert"))
            val c = (res as SourceSearchResult.Success).candidates.single()
            assertEquals("Dune", c.title)
            assertEquals("Frank Herbert", c.author)
            assertEquals("9780441172719", c.isbn)
            assertEquals("Chilton Books", c.publisher)
            assertEquals("1965", c.publishedDate)
            assertEquals("en", c.language)
            assertEquals(listOf("Paul Atreides"), c.characters.map { it.name })
            assertEquals(listOf("Arrakis"), c.places.map { it.name })

            val req = server.takeRequest()
            assertTrue(req.path!!.startsWith("/search.json?"))
            assertTrue(req.path!!.contains("title=Dune"))
            assertTrue(req.path!!.contains("author=Frank"))
        }
    }

    @Test
    fun wikidataParsesSeriesPositionCharactersPlacesAndHandlesHttp429RetryAfter() = runBlocking {
        val retryWaits = mutableListOf<Long>()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "2"))
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("wikidata_search.json")))
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("wikidata_entities_work.json")))
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("wikidata_entities_refs.json")))

            val provider = WikidataMetadataProvider(
                appVersion = "1.0.3",
                apiBaseUrl = server.url("/").toString(),
                client = fastClient(),
                rateLimiter = MetadataRateLimiter(0L),
                retrySleepFn = { ms -> retryWaits += ms },
            )
            val res = provider.search(BookMetadataQuery(isbn = "9780441172719"))
            assertTrue(res is SourceSearchResult.Success)
            val c = (res as SourceSearchResult.Success).candidates.single()

            assertEquals(listOf(2000L), retryWaits)
            assertEquals("Q190192", c.wikidataQid)
            assertEquals("Q837705", c.seriesWikidataQid)
            assertEquals("Dune", c.seriesName)
            assertEquals("1", c.seriesPosition)
            assertEquals("Série de livros de ficção científica criada por Frank Herbert.", c.seriesSummary)
            assertEquals("9780441172719", c.isbn)
            assertEquals("/works/OL893415W", c.openLibraryKey)
            assertEquals("en", c.language)

            // P674 structured characters with descriptions and aliases
            assertEquals(listOf("Paul Atreides", "Lady Jessica"), c.characters.map { it.name })
            val paul = c.characters.first()
            assertEquals(MetadataSource.WIKIDATA, paul.source)
            assertFalse(paul.fromFreeText)
            assertEquals("Protagonista da série Duna.", paul.description)
            assertEquals(listOf("Muad'Dib", "Usul"), paul.aliases)

            // P840 structured narrative locations with descriptions and aliases
            assertEquals(listOf("Arrakis", "Caladan"), c.places.map { it.name })
            val arrakis = c.places.first()
            assertEquals(MetadataSource.WIKIDATA, arrakis.source)
            assertFalse(arrakis.fromFreeText)
            assertEquals("Planeta desértico fictício, fonte da especiaria melange.", arrakis.description)
            assertEquals(listOf("Duna"), arrakis.aliases)

            val firstReq = server.takeRequest()
            assertEquals(MetadataUserAgent.forApp("1.0.3"), firstReq.getHeader("User-Agent"))
        }
    }

    @Test
    fun wikidataFiltersOutVideoGamesAndWikimediaLists() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"search":[{"id":"Q111"},{"id":"Q222"}]}""",
                ),
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
          {
            "entities": {
              "Q111": {
                "id": "Q111",
                "labels": { "en": { "value": "Dune" } },
                "descriptions": { "pt": { "value": "jogo eletrônico de 1992" } },
                "claims": {
                  "P31": [{ "mainsnak": { "datavalue": { "value": { "id": "Q7889" } } } }],
                  "P123": [{ "mainsnak": { "datavalue": { "value": { "id": "Q99" } } } }]
                }
              },
              "Q222": {
                "id": "Q222",
                "labels": { "en": { "value": "Dune" } },
                "descriptions": { "pt": { "value": "lista de um projeto Wikimedia" } },
                "claims": {
                  "P31": [{ "mainsnak": { "datavalue": { "value": { "id": "Q13406463" } } } }]
                }
              }
            }
          }
                    """.trimIndent(),
                ),
            )
            val provider = WikidataMetadataProvider(
                apiBaseUrl = server.url("/").toString(),
                client = fastClient(),
                rateLimiter = MetadataRateLimiter(0L),
            )
            val res = provider.search(BookMetadataQuery(title = "Dune")) as SourceSearchResult.Success
            assertTrue("Non-book items (video games, Wikimedia lists) must be filtered out", res.candidates.isEmpty())
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun wikidataFailsClearlyWhenRetryAfterExceedsCap() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "60"))
            val provider = WikidataMetadataProvider(
                appVersion = "1.0.3",
                apiBaseUrl = server.url("/").toString(),
                client = fastClient(),
                rateLimiter = MetadataRateLimiter(0L),
                maxRetryAfterMs = 5000L,
            )
            val res = provider.search(BookMetadataQuery(isbn = "9780441172719"))
            assertTrue(res is SourceSearchResult.Failed)
            assertTrue((res as SourceSearchResult.Failed).message.contains("429"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun hardcoverSkipsSilentlyWithoutTokenAndSendsZeroRequests() = runBlocking {
        MockWebServer().use { server ->
            val provider = HardcoverMetadataProvider(
                tokenProvider = { null },
                endpointUrl = server.url("/v1/graphql").toString(),
                client = fastClient(),
                rateLimiter = MetadataRateLimiter(0L),
            )
            val res = provider.search(BookMetadataQuery(isbn = "9780441172719"))
            assertTrue(res is SourceSearchResult.Skipped)
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun hardcoverQueriesIsbnAndTitleWithBearerHeaderAndParsesSeriesOrderAndCharacters() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("hardcover_isbn.json")))
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("hardcover_books.json")))

            val provider = HardcoverMetadataProvider(
                tokenProvider = { "hc_pat_test_token" },
                appVersion = "1.0.3",
                endpointUrl = server.url("/v1/graphql").toString(),
                client = fastClient(),
                rateLimiter = MetadataRateLimiter(0L),
            )

            val isbnRes = provider.search(BookMetadataQuery(isbn = "9780441172719")) as SourceSearchResult.Success
            val book1 = isbnRes.candidates.single()
            assertEquals("1001", book1.hardcoverId)
            assertEquals("55", book1.seriesHardcoverId)
            assertEquals("Dune Chronicles", book1.seriesName)
            assertEquals("1", book1.seriesPosition)
            assertEquals("Ace", book1.publisher)
            assertEquals("en", book1.language)
            assertEquals(listOf("Paul Atreides", "Chani"), book1.characters.map { it.name })
            assertEquals("Heir to House Atreides who rises as leader of the Fremen.", book1.characters.first().description)
            assertTrue(book1.characters.all { it.source == MetadataSource.HARDCOVER && !it.fromFreeText })

            val req1 = server.takeRequest()
            assertEquals("Bearer hc_pat_test_token", req1.getHeader("Authorization"))
            assertEquals(MetadataUserAgent.forApp("1.0.3"), req1.getHeader("User-Agent"))
            assertTrue(req1.body.readUtf8().contains("book_characters"))

            val titleRes = provider.search(BookMetadataQuery(title = "Dune Messiah", author = "Frank Herbert")) as SourceSearchResult.Success
            val book2 = titleRes.candidates.single()
            assertEquals("Dune Messiah", book2.title)
            assertEquals("2", book2.seriesPosition)
            assertEquals("9780441172696", book2.isbn)
            assertEquals(listOf("Alia Atreides"), book2.characters.map { it.name })
        }
    }

    @Test
    fun hardcoverHandlesUnauthorizedAndGraphQlErrorsCleanly() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"errors":[{"message":"invalid query"}]}"""))

            val provider = HardcoverMetadataProvider(
                tokenProvider = { "Bearer expired_token" },
                endpointUrl = server.url("/v1/graphql").toString(),
                client = fastClient(),
                rateLimiter = MetadataRateLimiter(0L),
            )
            val r401 = provider.search(BookMetadataQuery(title = "Dune"))
            assertTrue(r401 is SourceSearchResult.Failed)
            assertTrue((r401 as SourceSearchResult.Failed).message.contains("Token da Hardcover"))

            val rGql = provider.search(BookMetadataQuery(title = "Dune"))
            assertTrue(rGql is SourceSearchResult.Failed)
            assertTrue((rGql as SourceSearchResult.Failed).message.contains("invalid query"))

            // Should not duplicate "Bearer " prefix when user pasted it
            assertEquals("Bearer expired_token", server.takeRequest().getHeader("Authorization"))
        }
    }

    @Test
    fun hardcoverIncludesSharedBookAndEditionFieldsAcrossAllFourQueryBranches() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("hardcover_isbn.json")))
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("hardcover_books.json")))
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("hardcover_books.json")))
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("hardcover_books.json")))

            val provider = HardcoverMetadataProvider(
                tokenProvider = { "hc_pat_test_token" },
                appVersion = "1.0.3",
                endpointUrl = server.url("/v1/graphql").toString(),
                client = fastClient(),
                rateLimiter = MetadataRateLimiter(0L),
            )

            val cases = listOf(
                Triple(
                    BookMetadataQuery(isbn = "9780441172719"),
                    "query BookByIsbn(",
                    mapOf("isbn" to "9780441172719"),
                ),
                Triple(
                    BookMetadataQuery(title = "Dune Messiah", author = "Frank Herbert"),
                    "query SearchBooksByTitleAndAuthor(",
                    mapOf("title" to "%Dune Messiah%", "author" to "%Frank Herbert%"),
                ),
                Triple(
                    BookMetadataQuery(title = "Dune Messiah"),
                    "query SearchBooksByTitle(",
                    mapOf("title" to "%Dune Messiah%"),
                ),
                Triple(
                    BookMetadataQuery(author = "Frank Herbert"),
                    "query SearchBooksByAuthor(",
                    mapOf("author" to "%Frank Herbert%"),
                ),
            )

            for ((query, expectedOperation, expectedVars) in cases) {
                val result = provider.search(query) as SourceSearchResult.Success
                assertEquals(1, result.candidates.size)

                val requestBody = server.takeRequest().body.readUtf8()
                val payload = Json.parseToJsonElement(requestBody).jsonObject
                val gql = payload["query"]!!.jsonPrimitive.content
                val vars = payload["variables"]!!.jsonObject

                assertTrue("Expected $expectedOperation in query:\n$gql", gql.contains(expectedOperation))
                for ((key, value) in expectedVars) {
                    assertEquals(value, vars[key]?.jsonPrimitive?.content)
                }
                assertTrue(gql.contains("book_characters(limit: 20)"))
                assertTrue(gql.contains("book_series"))
                assertTrue(gql.contains("contributions { author { name } }"))
                assertTrue(gql.contains("isbn_13"))
                assertTrue(gql.contains("isbn_10"))
                assertTrue(gql.contains("publisher { name }"))
                assertTrue(gql.contains("language { language }"))
            }
        }
    }

    @Test
    fun openLibraryIsbnFallbackOmitsIsbnParamAndRetriesWithCleanedTitle() = runBlocking {
        MockWebServer().use { server ->
            // 1. Direct ISBN lookup misses (404)
            server.enqueue(MockResponse().setResponseCode(404))
            // 2. Catalog search with noisy raw title returns empty
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"docs":[]}"""))
            // 3. Catalog search with cleaned title succeeds
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"docs":[{"key":"/works/OL200W","title":"A Little Hatred","author_name":["Joe Abercrombie"],"first_publish_year":2019}]}""",
                ),
            )

            val provider = OpenLibraryMetadataProvider(
                appVersion = "1.0.3",
                baseUrl = server.url("/").toString(),
                client = fastClient(),
                rateLimiter = MetadataRateLimiter(0L),
            )
            val res = provider.search(
                BookMetadataQuery(
                    isbn = "9780316187169",
                    title = "A Little Hatred (The Age of Madness, Book 1)",
                    author = "Joe Abercrombie",
                ),
            ) as SourceSearchResult.Success

            assertEquals(1, res.candidates.size)
            assertEquals("A Little Hatred", res.candidates.single().title)
            assertEquals("Joe Abercrombie", res.candidates.single().author)

            val req1 = server.takeRequest()
            assertEquals("/isbn/9780316187169.json", req1.path)

            val req2 = server.takeRequest()
            assertTrue(req2.path!!.startsWith("/search.json?"))
            assertFalse("ISBN fallback must omit isbn= query parameter", req2.path!!.contains("isbn="))
            assertEquals("A Little Hatred (The Age of Madness, Book 1)", req2.requestUrl?.queryParameter("title"))
            assertEquals("Joe Abercrombie", req2.requestUrl?.queryParameter("author"))

            val req3 = server.takeRequest()
            assertTrue(req3.path!!.startsWith("/search.json?"))
            assertFalse(req3.path!!.contains("isbn="))
            assertEquals("A Little Hatred", req3.requestUrl?.queryParameter("title"))
            assertEquals("Joe Abercrombie", req3.requestUrl?.queryParameter("author"))
        }
    }

    @Test
    fun wikidataSearchUsesFullTextWithAuthorCleanTitlePrefixAndDeduplicatesQids() = runBlocking {
        MockWebServer().use { server ->
            // 1. Full-text search with cleaned title + author returns Q190192
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"query":{"search":[{"title":"Q190192"}]}}""",
                ),
            )
            // 2. wbsearchentities with cleaned title only (no author) returns duplicate Q190192 + Q999
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"search":[{"id":"Q190192"},{"id":"Q999"}]}""",
                ),
            )
            // 3. wbgetentities returns Q190192
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("wikidata_entities_work.json")))
            // 4. wbgetentities for refs
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("wikidata_entities_refs.json")))

            val provider = WikidataMetadataProvider(
                appVersion = "1.0.3",
                apiBaseUrl = server.url("/").toString(),
                client = fastClient(),
                rateLimiter = MetadataRateLimiter(0L),
            )
            val res = provider.search(
                BookMetadataQuery(
                    title = "Dune: Special Edition (Dune Chronicles, Book 1)",
                    author = "Frank Herbert",
                ),
            ) as SourceSearchResult.Success

            assertEquals(1, res.candidates.size)
            assertEquals("Q190192", res.candidates.single().wikidataQid)

            val req1 = server.takeRequest()
            assertEquals("query", req1.requestUrl?.queryParameter("action"))
            assertEquals("search", req1.requestUrl?.queryParameter("list"))
            assertEquals("Dune Frank Herbert", req1.requestUrl?.queryParameter("srsearch"))

            val req2 = server.takeRequest()
            assertEquals("wbsearchentities", req2.requestUrl?.queryParameter("action"))
            assertEquals("Dune", req2.requestUrl?.queryParameter("search"))
            assertEquals("en", req2.requestUrl?.queryParameter("language"))

            val req3 = server.takeRequest()
            assertEquals("wbgetentities", req3.requestUrl?.queryParameter("action"))
            assertEquals("Q190192|Q999", req3.requestUrl?.queryParameter("ids"))
        }
    }

    @Test
    fun wikidataFallsBackToPortugueseLabelSearchWhenEnglishReturnsEmpty() = runBlocking {
        MockWebServer().use { server ->
            // 1. wbsearchentities language=en returns empty
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"search":[]}"""))
            // 2. wbsearchentities language=pt returns Q190192
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"search":[{"id":"Q190192"}]}"""))
            // 3. wbgetentities work + refs
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("wikidata_entities_work.json")))
            server.enqueue(MockResponse().setResponseCode(200).setBody(fixture("wikidata_entities_refs.json")))

            val provider = WikidataMetadataProvider(
                appVersion = "1.0.3",
                apiBaseUrl = server.url("/").toString(),
                client = fastClient(),
                rateLimiter = MetadataRateLimiter(0L),
            )
            val res = provider.search(BookMetadataQuery(title = "Duna")) as SourceSearchResult.Success
            assertEquals(1, res.candidates.size)

            val req1 = server.takeRequest()
            assertEquals("en", req1.requestUrl?.queryParameter("language"))
            val req2 = server.takeRequest()
            assertEquals("pt", req2.requestUrl?.queryParameter("language"))
            assertEquals("Duna", req2.requestUrl?.queryParameter("search"))
        }
    }

    @Test
    fun offlineNetworkFailureReturnsFailedResultInsteadOfThrowing() = runBlocking {
        val provider = OpenLibraryMetadataProvider(
            baseUrl = "http://127.0.0.1:1/",
            client = fastClient(),
            rateLimiter = MetadataRateLimiter(0L),
        )
        val res = provider.search(BookMetadataQuery(title = "Dune"))
        assertTrue(res is SourceSearchResult.Failed)
        assertTrue((res as SourceSearchResult.Failed).message.isNotBlank())
    }
}
