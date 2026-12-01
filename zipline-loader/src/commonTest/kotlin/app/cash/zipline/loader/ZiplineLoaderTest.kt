/*
 * Copyright (C) 2021 Square, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package app.cash.zipline.loader

import app.cash.turbine.test
import app.cash.zipline.EventListener
import app.cash.zipline.Zipline
import app.cash.zipline.ZiplineManifest
import app.cash.zipline.loader.internal.fetcher.LoadedManifest
import app.cash.zipline.loader.internal.getApplicationManifestFileName
import app.cash.zipline.loader.internal.systemEpochMsClock
import app.cash.zipline.loader.testing.LoaderTestFixtures
import app.cash.zipline.loader.testing.LoaderTestFixtures.Companion.ALPHA_URL
import app.cash.zipline.loader.testing.LoaderTestFixtures.Companion.BRAVO_URL
import app.cash.zipline.loader.testing.LoaderTestFixtures.Companion.MANIFEST_URL
import app.cash.zipline.loader.testing.LoaderTestFixtures.Companion.assertDownloadedToEmbeddedManifest
import app.cash.zipline.loader.testing.LoaderTestFixtures.Companion.createJs
import app.cash.zipline.loader.testing.LoaderTestFixtures.Companion.createRelativeManifest
import app.cash.zipline.testing.systemFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.modules.EmptySerializersModule
import okio.ByteString
import okio.FileSystem
import okio.Path

@Suppress("UnstableApiUsage")
@ExperimentalCoroutinesApi
class ZiplineLoaderTest {
  private val tester = LoaderTester()

  private lateinit var loader: ZiplineLoader
  private lateinit var httpClient: FakeZiplineHttpClient
  private lateinit var embeddedFileSystem: FileSystem
  private lateinit var embeddedDir: Path
  private lateinit var cache: ZiplineCache

  private val testFixtures = LoaderTestFixtures()

  @BeforeTest
  fun setUp() {
    tester.beforeTest()
    loader = tester.loader
    httpClient = tester.httpClient
    embeddedFileSystem = tester.embeddedFileSystem
    embeddedDir = tester.embeddedDir
    cache = tester.cache
  }

  @AfterTest
  fun tearDown() {
    tester.afterTest()
  }

  @Test
  fun successfullyLoadsZiplineManifestIntoZipline() = runBlocking {
    httpClient.filePathToByteString = mapOf(
      ALPHA_URL to testFixtures.alphaByteString,
      BRAVO_URL to testFixtures.bravoByteString,
    )
    val zipline = loader.loadOrFail("test", testFixtures.manifest)
    assertEquals(
      zipline.getLog(),
      """
      |alpha loaded
      |bravo loaded
      |
      """.trimMargin(),
    )
    zipline.close()
  }

  @Test
  fun loadsOnceWhenLocalNotFreshWithOneManifestUrlEmission() = runBlocking {
    tester.seedEmbedded("red", "apple")

    val baseUrl = "https://example.com/files"
    val applicationName = "red"

    val firetruckZiplineFileByteString =
      testFixtures.createZiplineFile(createJs("firetruck"), "firetruck.js")
    val firetruckManifest =
      createRelativeManifest("firetruck", firetruckZiplineFileByteString.sha256())
    val firetruckManifestUrl =
      "$baseUrl/firetruck/${getApplicationManifestFileName(applicationName)}"

    httpClient.filePathToByteString = mapOf(
      firetruckManifestUrl to firetruckManifest.manifestBytes,
      "$baseUrl/firetruck/firetruck.zipline" to firetruckZiplineFileByteString,
    )

    val manifestUrlFlow = flowOf(firetruckManifestUrl)
    loader.load(
      applicationName = "red",
      freshnessChecker = DefaultFreshnessCheckerNotFresh,
      manifestUrlFlow = manifestUrlFlow,
      initializer = {},
    ).test {
      assertEquals(
        "firetruck loaded\n",
        (awaitItem() as LoadResult.Success).zipline.quickJs.evaluate(
          "globalThis.log",
          "assert.js",
        ),
      )
      awaitComplete()
    }
  }

  @Test
  fun loadsOnceWhenLocalFreshWithAManifestUrlEmission() = runBlocking {
    tester.seedEmbedded("red", "apple")

    val baseUrl = "https://example.com/files"
    val applicationName = "red"

    val firetruckZiplineFileByteString =
      testFixtures.createZiplineFile(createJs("firetruck"), "firetruck.js")
    val firetruckManifest =
      createRelativeManifest("firetruck", firetruckZiplineFileByteString.sha256())
    val firetruckManifestUrl =
      "$baseUrl/firetruck/${getApplicationManifestFileName(applicationName)}"

    httpClient.filePathToByteString = mapOf(
      firetruckManifestUrl to firetruckManifest.manifestBytes,
      "$baseUrl/firetruck/firetruck.zipline" to firetruckZiplineFileByteString,
    )

    val manifestUrlFlow = flowOf(firetruckManifestUrl)
    loader.load(
      applicationName = "red",
      freshnessChecker = FakeFreshnessCheckerFresh,
      manifestUrlFlow = manifestUrlFlow,
      initializer = {},
    ).test {
      assertEquals(
        "apple",
        (
        (awaitItem() as LoadResult.Success).zipline.quickJs.evaluate(
          "globalThis.log",
          "assert.js",
        ) as String
        ).removeSuffix(" loaded\n"),
      )
      awaitComplete()
    }
  }

  @Test
  fun loadsManifestFromUrl() = runBlocking {
    httpClient.filePathToByteString = mapOf(
      MANIFEST_URL to testFixtures.manifestNoBaseUrlByteString,
      ALPHA_URL to testFixtures.alphaByteString,
      BRAVO_URL to testFixtures.bravoByteString,
    )
    val zipline = (
      loader.loadOnce(
      applicationName = "test",
      freshnessChecker = DefaultFreshnessCheckerNotFresh,
      manifestUrl = MANIFEST_URL,
    ) as LoadResult.Success
    ).zipline
    assertEquals(
      zipline.getLog(),
      """
      |alpha loaded
      |bravo loaded
      |
      """.trimMargin(),
    )
    zipline.close()
  }

  @Test
  fun loaderUsesCache() = runBlocking {
    // load, no cache hit, download
    httpClient.filePathToByteString = mapOf(
      MANIFEST_URL to testFixtures.manifestNoBaseUrlByteString,
      ALPHA_URL to testFixtures.alphaByteString,
      BRAVO_URL to testFixtures.bravoByteString,
    )
    val ziplineColdCache = (
      loader.loadOnce(
      applicationName = "test",
      freshnessChecker = FakeFreshnessCheckerFresh,
      manifestUrl = MANIFEST_URL,
    ) as LoadResult.Success
    ).zipline
    assertEquals(
      ziplineColdCache.quickJs.evaluate("globalThis.log", "assert.js"),
      """
      |alpha loaded
      |bravo loaded
      |
      """.trimMargin(),
    )
    ziplineColdCache.close()

    // load, cache hit, no download
    httpClient.filePathToByteString = mapOf(
      MANIFEST_URL to testFixtures.manifestNoBaseUrlByteString,
      // Note no actual alpha/bravo files are available on the network
    )
    val ziplineWarmedCache = (
      loader.loadOnce(
      applicationName = "test",
      freshnessChecker = FakeFreshnessCheckerFresh,
      manifestUrl = MANIFEST_URL,
      ) as LoadResult.Success
    ).zipline
    assertEquals(
      ziplineWarmedCache.quickJs.evaluate("globalThis.log", "assert.js"),
      """
      |alpha loaded
      |bravo loaded
      |
      """.trimMargin(),
    )
    ziplineWarmedCache.close()
  }

  @Test
  fun cachedManifestFreshAtAdvancesAfterSuccessfulNetworkFetchOfUnchangedCode() = runBlocking {
    val observedFreshAtEpochMs = mutableListOf<Long>()
    val freshnessChecker = object : FreshnessChecker {
      override fun isFresh(manifest: ZiplineManifest, freshAtEpochMs: Long): Boolean {
        observedFreshAtEpochMs += freshAtEpochMs
        return freshAtEpochMs >= 4_000L
      }
    }

    // First load: the cache is empty, so the manifest is fetched from the network.
    httpClient.filePathToByteString = mapOf(
      MANIFEST_URL to testFixtures.manifestNoBaseUrlByteString,
      ALPHA_URL to testFixtures.alphaByteString,
      BRAVO_URL to testFixtures.bravoByteString,
    )
    val ziplineColdCache = (
      loader.loadOnce(
      applicationName = "test",
      freshnessChecker = freshnessChecker,
      manifestUrl = MANIFEST_URL,
    ) as LoadResult.Success
    ).zipline
    ziplineColdCache.close()
    assertEquals(emptyList(), observedFreshAtEpochMs)

    // Second load, at a later time: the cached manifest is stale relative to the clock, so
    // the same manifest is fetched from the network again. That successful fetch must
    // advance the cached manifest's fresh-at timestamp to the new fetch time.
    tester.nowMillis += 4_000L
    val ziplineStaleCache = (
      loader.loadOnce(
      applicationName = "test",
      freshnessChecker = freshnessChecker,
      manifestUrl = MANIFEST_URL,
    ) as LoadResult.Success
    ).zipline
    ziplineStaleCache.close()
    assertEquals(listOf(1_000L), observedFreshAtEpochMs)

    // Third load: the freshness checker must now see the manifest as fetched at 5_000.
    val ziplineWarmedCache = (
      loader.loadOnce(
      applicationName = "test",
      freshnessChecker = freshnessChecker,
      manifestUrl = MANIFEST_URL,
    ) as LoadResult.Success
    ).zipline
    ziplineWarmedCache.close()
    assertEquals(listOf(1_000L, 5_000L), observedFreshAtEpochMs)
  }

  @Test
  fun loaderUsesResourcesBeforeCacheButManifestOverNetwork() = runBlocking {
    // seed the resources FS with zipline files
    embeddedFileSystem.createDirectories(embeddedDir)
    embeddedFileSystem.write(embeddedDir / testFixtures.alphaSha256Hex) {
      write(testFixtures.alphaByteString)
    }
    embeddedFileSystem.write(embeddedDir / testFixtures.bravoSha256Hex) {
      write(testFixtures.bravoByteString)
    }

    // load, resources hit, no download via cache
    httpClient.filePathToByteString = mapOf(
      MANIFEST_URL to testFixtures.manifestByteString,
      // Note no actual alpha/bravo files are available on the cache / network
    )
    val zipline = (
      loader.loadOnce(
      applicationName = "test",
      freshnessChecker = FakeFreshnessCheckerFresh,
      manifestUrl = MANIFEST_URL,
    ) as LoadResult.Success
    ).zipline
    assertEquals(
      zipline.getLog(),
      """
      |alpha loaded
      |bravo loaded
      |
      """.trimMargin(),
    )
    zipline.close()
  }

  @Test
  fun downloadToDirectoryThenLoadFromAsEmbedded() = runBlocking {
    val downloadFileSystem = systemFileSystem
    val downloadDir = tester.tempDir / "downloads"

    assertFalse(downloadFileSystem.exists(downloadDir / getApplicationManifestFileName("test")))
    assertFalse(downloadFileSystem.exists(downloadDir / testFixtures.alphaSha256Hex))
    assertFalse(downloadFileSystem.exists(downloadDir / testFixtures.bravoSha256Hex))

    httpClient.filePathToByteString = mapOf(
      MANIFEST_URL to testFixtures.manifestNoBaseUrlByteString,
      ALPHA_URL to testFixtures.alphaByteString,
      BRAVO_URL to testFixtures.bravoByteString,
    )
    loader.download("test", downloadFileSystem, downloadDir, MANIFEST_URL)

    assertDownloadedToEmbeddedManifest(
      testFixtures.manifest,
      downloadFileSystem.read(downloadDir / getApplicationManifestFileName("test")) {
        readByteString()
      },
    )
    assertTrue(downloadFileSystem.exists(downloadDir / testFixtures.alphaSha256Hex))
    assertEquals(
      testFixtures.alphaByteString,
      downloadFileSystem.read(downloadDir / testFixtures.alphaSha256Hex) { readByteString() },
    )
    assertTrue(downloadFileSystem.exists(downloadDir / testFixtures.bravoSha256Hex))
    assertEquals(
      testFixtures.bravoByteString,
      downloadFileSystem.read(downloadDir / testFixtures.bravoSha256Hex) { readByteString() },
    )

    // Load into Zipline.
    val zipline = loader.loadOrFail("test", testFixtures.manifest)
    assertEquals(
      zipline.getLog(),
      """
      |alpha loaded
      |bravo loaded
      |
      """.trimMargin(),
    )
    zipline.close()
  }

  @Test
  fun downloadToDirectory() = runBlocking {
    val fileSystem = systemFileSystem
    val downloadDir = tester.tempDir / "downloads"

    assertFalse(fileSystem.exists(downloadDir / getApplicationManifestFileName("test")))
    assertFalse(fileSystem.exists(downloadDir / testFixtures.alphaSha256Hex))
    assertFalse(fileSystem.exists(downloadDir / testFixtures.bravoSha256Hex))

    httpClient.filePathToByteString = mapOf(
      MANIFEST_URL to testFixtures.manifestByteString,
      ALPHA_URL to testFixtures.alphaByteString,
      BRAVO_URL to testFixtures.bravoByteString,
    )
    loader.download(
      "test",
      EventListener.NONE,
      fileSystem,
      downloadDir,
      testFixtures.embeddedLoadedManifest,
    )

    // check that files have been downloaded to downloadDir as expected
    assertTrue(fileSystem.exists(downloadDir / getApplicationManifestFileName("test")))
    assertDownloadedToEmbeddedManifest(
      testFixtures.manifest,
      fileSystem.read(downloadDir / getApplicationManifestFileName("test")) { readByteString() },
    )
    assertTrue(fileSystem.exists(downloadDir / testFixtures.alphaSha256Hex))
    assertEquals(
      testFixtures.alphaByteString,
      fileSystem.read(downloadDir / testFixtures.alphaSha256Hex) { readByteString() },
    )
    assertTrue(fileSystem.exists(downloadDir / testFixtures.bravoSha256Hex))
    assertEquals(
      testFixtures.bravoByteString,
      fileSystem.read(downloadDir / testFixtures.bravoSha256Hex) { readByteString() },
    )
  }

  @Test
  fun loadContinuously() = runBlocking {
    val baseUrl = "https://example.com/files"
    val applicationName = "red"
    val appleZiplineFileByteString = testFixtures.createZiplineFile(createJs("apple"), "apple.js")
    val appleManifest = createRelativeManifest("apple", appleZiplineFileByteString.sha256())
    val appleManifestUrl = "$baseUrl/apple/${getApplicationManifestFileName(applicationName)}"

    val firetruckZiplineFileByteString =
      testFixtures.createZiplineFile(createJs("firetruck"), "firetruck.js")
    val firetruckManifest =
      createRelativeManifest("firetruck", firetruckZiplineFileByteString.sha256())
    val firetruckManifestUrl =
      "$baseUrl/firetruck/${getApplicationManifestFileName(applicationName)}"

    httpClient.filePathToByteString = mapOf(
      appleManifestUrl to appleManifest.manifestBytes,
      "$baseUrl/apple/apple.zipline" to appleZiplineFileByteString,
      firetruckManifestUrl to firetruckManifest.manifestBytes,
      "$baseUrl/firetruck/firetruck.zipline" to firetruckZiplineFileByteString,
    )

    val manifestUrlFlow = flowOf(appleManifestUrl, firetruckManifestUrl)
    loader.load(
      applicationName = "red",
      freshnessChecker = DefaultFreshnessCheckerNotFresh,
      manifestUrlFlow = manifestUrlFlow,
      initializer = {},
    ).test {
      assertEquals(
        "apple",
        (
          (awaitItem() as LoadResult.Success).zipline.quickJs.evaluate(
          "globalThis.log",
            "assert.js",
        ) as String
        ).removeSuffix(
          " loaded\n",
        ),
      )
      assertEquals(
        "firetruck",
        (
          (awaitItem() as LoadResult.Success).zipline.quickJs.evaluate(
            "globalThis.log",
            "assert.js",
          ) as String
        ).removeSuffix(" loaded\n"),
      )
      awaitComplete()
    }
  }

  @Test
  fun freshestCachedOrEmbeddedManifestTakesPrecedence() = runBlocking {
    cache.pinManifest("test", LoadedManifest(testFixtures.manifestByteString, freshAtEpochMs = 25L), tester.nowMillis)

    // Embedded code is fresher than cached code
    tester.seedEmbedded("test", "test", freshAtEpochMs = 100L)

    val zipline = (
      loader.loadOnce(
        applicationName = "test",
        freshnessChecker = FakeFreshnessCheckerFresh,
        manifestUrl = MANIFEST_URL,
      ) as LoadResult.Success
      ).zipline

    // Loaded the embedded "test" code, not the cached "alpha/bravo" code
    assertEquals(
      """
      |test loaded
      |
      """.trimMargin(),
      zipline.getLog(),
    )
    zipline.close()
  }

  @Test
  fun loadsManifestFromCacheAndThenFromUrlWhenUrlChanged() = runBlocking {
    tester.seedEmbedded("test", "test", freshAtEpochMs = 100L)

    val urlFlow = MutableSharedFlow<String>(replay = 1).apply { emit(MANIFEST_URL) }

    loader.load(
      applicationName = "test",
      freshnessChecker = FakeFreshnessCheckerFresh,
      manifestUrlFlow = urlFlow,
    ).test {
      val cachedZipline = (awaitItem() as LoadResult.Success).zipline
      assertEquals(
        cachedZipline.getLog(),
        """
        |test loaded
        |
        """.trimMargin(),
      )
      cachedZipline.close()

      httpClient.filePathToByteString = mapOf(
        MANIFEST_URL to testFixtures.manifestNoBaseUrlByteString,
        ALPHA_URL to testFixtures.alphaByteString,
        BRAVO_URL to testFixtures.bravoByteString,
      )

      // Re-emit URL to trigger a new load
      urlFlow.emit(MANIFEST_URL)

      val networkZipline = (awaitItem() as LoadResult.Success).zipline
      assertEquals(
        networkZipline.getLog(),
        """
        |alpha loaded
        |bravo loaded
        |
        """.trimMargin(),
      )

      networkZipline.close()
    }
  }

  @Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER") // Access :zipline-loader internals.
  private fun Zipline.getLog(): String? = app.cash.zipline.internal.getLog(quickJs)

  private suspend fun ZiplineLoader.loadOrFail(
    applicationName: String,
    manifest: ZiplineManifest,
    initializer: (Zipline) -> Unit = {},
  ): Zipline {
    return loadFromManifest(
      applicationName = applicationName,
      eventListener = EventListener.NONE,
      loadedManifest = LoadedManifest(ByteString.EMPTY, manifest, 1L),
      serializersModule = EmptySerializersModule(),
      initializer = initializer,
      nowEpochMs = systemEpochMsClock(),
    )
  }
}
