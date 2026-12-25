package net.ryuya_dev.packageinstallercompat

import android.content.SharedPreferences
import android.os.Process
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.Properties
import java.util.zip.CRC32
import net.ryuya_dev.packageinstallercompat.DexFeatureCache.ScanResult
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** CrashGuard・DexFeatureCache・GuardStatus 連携の動作を検証する単体テスト。 */
class CrashGuardAndDexFeatureCacheTest {
    @Before
    fun setUp() {
        DexFeatureCache.clearMemoryCacheForTest()
    }

    @Test
    fun crashGuardBlocksAfterThreeStrikesAndResetsOnVersionOrHostChange() {
        var state = CrashGuard.State()
        repeat(CrashGuard.MAX_STRIKES) {
            val (allowed, next) = CrashGuard.evaluateBegin(state, moduleVersion = 27, hostSignature = "fp1|100|1")
            assertTrue(allowed)
            state = next
        }
        val (blocked, blockedState) = CrashGuard.evaluateBegin(state, moduleVersion = 27, hostSignature = "fp1|100|1")
        assertFalse(blocked)
        assertTrue(blockedState.disabled)

        val (afterModuleBump, upgraded) = CrashGuard.evaluateBegin(
            blockedState,
            moduleVersion = 28,
            hostSignature = "fp1|100|1",
        )
        assertTrue(afterModuleBump)
        assertEquals(1, upgraded.strikes)
        assertFalse(upgraded.disabled)

        val (afterHostUpdate, hostUpdated) = CrashGuard.evaluateBegin(
            blockedState,
            moduleVersion = 27,
            hostSignature = "fp1|200|2",
        )
        assertTrue(afterHostUpdate)
        assertEquals(1, hostUpdated.strikes)

        val (afterEpochReset, epochReset) = CrashGuard.evaluateBegin(
            blockedState,
            moduleVersion = 27,
            hostSignature = "fp1|100|1",
            resetEpoch = 1796650000000L,
        )
        assertTrue(afterEpochReset)
        assertEquals(1, epochReset.strikes)
        assertEquals(1796650000000L, epochReset.resetEpoch)
        assertFalse(epochReset.disabled)
    }

    @Test
    fun crashGuardPersistsAcrossDiskAttemptsAndSeparatesProcessesInDeviceProtectedFiles() {
        val tempRoot = Files.createTempDirectory("pic_guard_test").toFile()
        try {
            val deDir = File(tempRoot, "de_data").apply { mkdirs() }
            val mainFile = CrashGuard.appFile(
                deviceProtectedDataDir = deDir.absolutePath,
                dataDir = File(tempRoot, "ce_data").absolutePath,
                processName = "com.android.vending",
            )
            val bgFile = CrashGuard.appFile(
                deviceProtectedDataDir = deDir.absolutePath,
                dataDir = File(tempRoot, "ce_data").absolutePath,
                processName = "com.android.vending:background",
            )
            assertNotNull(mainFile)
            assertNotNull(bgFile)
            assertNotEquals(mainFile!!.absolutePath, bgFile!!.absolutePath)
            assertTrue(mainFile.absolutePath.contains("files${File.separator}${CrashGuard.GUARD_DIR_NAME}"))
            assertFalse(mainFile.absolutePath.contains("${File.separator}cache${File.separator}"))

            // 遅延 markHealthy が呼ばれる前に 3 回連続失敗すると 4 回目でブロックされる
            repeat(CrashGuard.MAX_STRIKES) {
                assertTrue(CrashGuard.beginAttempt(mainFile, "fp1|36|100|base", moduleVersion = 28))
            }
            assertFalse(CrashGuard.beginAttempt(mainFile, "fp1|36|100|base", moduleVersion = 28))
            // 別プロセスファイルは独立しておりブロックされない
            assertTrue(CrashGuard.beginAttempt(bgFile, "fp1|36|100|base", moduleVersion = 28))

            // 正常終了報告（markHealthy）でストライクがクリアされる
            CrashGuard.markHealthy(bgFile, "fp1|36|100|base", moduleVersion = 28)
            assertEquals(0, CrashGuard.readCurrentStrikes(bgFile))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun credentialProtectedStorageRequiresConfirmedUnlock() {
        assertNull(CrashGuard.appFile(dataDir = "/ce"))
        assertNull(DexFeatureCache.appCacheFile(dataDir = "/ce"))
        assertNull(CrashGuard.resolveDeviceProtectedFilesDir(dataDir = "/ce") { false })
        assertNull(CrashGuard.resolveDeviceProtectedFilesDir(dataDir = "/ce") { error("取得失敗") })
        assertEquals(File("/ce/files"), CrashGuard.resolveDeviceProtectedFilesDir(dataDir = "/ce") { true })
        assertEquals(File("/de/files"), CrashGuard.resolveDeviceProtectedFilesDir(
            deviceProtectedDataDir = "/de", dataDir = "/ce",
        ) { false })
    }

    @Test
    fun onlyConfirmedMissingForEveryScannerClearsTheStrike() {
        val directory = Files.createTempDirectory("pic-batch").toFile()
        try {
            val guard = File(directory, "guard")
            val cache = File(directory, "cache")
            val targets = setOf("one", "two")
            val batch = mutableMapOf(
                "one" to DexFeatureCache.scanFeature("one") { null },
                "two" to DexFeatureCache.scanFeature("two") { throw IOException() },
            )
            assertTrue(CrashGuard.beginAttempt(guard, "host", 33))
            assertEquals(ScanResult.Missing, batch["one"])
            assertEquals(ScanResult.Failed, batch["two"])
            if (DexFeatureCache.allMissing(targets, batch)) CrashGuard.markHealthy(guard, "host", 33)
            assertEquals(1, CrashGuard.readCurrentStrikes(guard))
            DexFeatureCache.AppCache(cache).store(batch)
            assertEquals(false, DexFeatureCache.readAppDisk(cache, "one")?.ready)
            assertNull(DexFeatureCache.readAppDisk(cache, "two"))
            assertFalse(DexFeatureCache.allMissing(targets, batch - "two"))
            batch["two"] = DexFeatureCache.scanFeature("two") { mapOf("name" to "value") }
            assertFalse(DexFeatureCache.allMissing(targets, batch))
            batch["two"] = ScanResult.Missing
            assertTrue(DexFeatureCache.allMissing(targets, batch))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun bridgeInitializationAndCloseFailuresInvalidateTheWholeBatch() {
        val targets = setOf("one", "two")
        for (failOnOpen in listOf(true, false)) {
            val results = DexFeatureCache.scanBatch(targets) {
                if (failOnOpen) throw UnsatisfiedLinkError()
                AutoCloseable { throw IOException() }.use {
                    targets.associateWith { ScanResult.Missing }
                }
            }
            assertEquals(targets.associateWith { ScanResult.Failed }, results)
            assertFalse(DexFeatureCache.allMissing(targets, results))
        }
    }

    @Test
    fun onePropertiesReadPerRegistrationAndNoneForMemoryHits() {
        var reads = 0
        fun registration() = DexFeatureCache.AppCache(File("unused")) {
            reads++
            Properties().apply { for (index in 1..3) setProperty("feature$index", "missing") }
        }
        repeat(2) {
            val cache = registration()
            for (index in 1..3) assertEquals(false, cache.read("feature$index")?.ready)
        }
        assertEquals(1, reads)
    }

    @Test
    fun failedStoreLeavesNoTemporaryFile() {
        val directory = Files.createTempDirectory("pic-store").toFile()
        try {
            val properties = Properties().apply { put("broken", Any()) }
            val destination = File(directory, "cache")
            assertTrue(runCatching { destination.storeAtomically(properties) }.isFailure)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun dexFeatureCacheResolvesThreeStageNativeLoadTargets() {
        val tempRoot = Files.createTempDirectory("pic_native_test").toFile()
        try {
            // 1段目: nativeLibraryDir/libdexkit.so が存在すれば最優先
            val nativeDir = File(tempRoot, "lib/arm64").apply { mkdirs() }
            val extractedSo = File(nativeDir, "libdexkit.so").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val stage1 = DexFeatureCache.resolveNativeLibraryTarget(
                nativeLibraryDir = nativeDir.absolutePath,
                sourceDir = null,
                supportedAbis = arrayOf("arm64-v8a"),
            )
            assertEquals(DexFeatureCache.NativeLoadTarget.AbsolutePath(extractedSo.absolutePath), stage1)

            // 2段目: 展開ファイルが無くても APK 内 STORED エントリを解決する
            val storedApk = File(tempRoot, "stored.apk")
            createTestApkWithLib(storedApk, "lib/arm64-v8a/libdexkit.so", ZipEntry.STORED)
            val stage2 = DexFeatureCache.resolveNativeLibraryTarget(
                nativeLibraryDir = File(tempRoot, "missing_lib").absolutePath,
                sourceDir = storedApk.absolutePath,
                supportedAbis = arrayOf("arm64-v8a"),
            )
            assertEquals(
                DexFeatureCache.NativeLoadTarget.AbsolutePath("${storedApk.absolutePath}!/lib/arm64-v8a/libdexkit.so"),
                stage2,
            )

            // 3段目: DEFLATED エントリのみの場合は System.loadLibrary フォールバック
            val deflatedApk = File(tempRoot, "deflated.apk")
            createTestApkWithLib(deflatedApk, "lib/arm64-v8a/libdexkit.so", ZipEntry.DEFLATED)
            val stage3 = DexFeatureCache.resolveNativeLibraryTarget(
                nativeLibraryDir = File(tempRoot, "missing_lib").absolutePath,
                sourceDir = deflatedApk.absolutePath,
                supportedAbis = arrayOf("arm64-v8a"),
            )
            assertEquals(DexFeatureCache.NativeLoadTarget.LibraryName("dexkit"), stage3)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun dexFeatureCacheDoesNotPersistMissingOnTransientExceptionAndRetries() {
        val tempRoot = Files.createTempDirectory("pic_dex_retry_test").toFile()
        try {
            val cacheFile = File(tempRoot, "files/${CrashGuard.GUARD_DIR_NAME}/dexkit_main.properties")
            val key = DexFeatureCache.buildAppKey(
                feature = DexFeatureCache.FEATURE_PLAY_STORE,
                apkPath = "/data/app/base.apk",
                apkLength = 1024L,
                apkLastModified = 100L,
                hostVersionCode = 500L,
                fingerprint = "fp1",
                sdkInt = 36,
                moduleVersion = 28,
            )

            // 1回目: UnsatisfiedLinkError（一時例外）-> STATE_MISSING を永続化しない
            val first = DexFeatureCache.resolveAppFeatureWithRunner(
                feature = DexFeatureCache.FEATURE_PLAY_STORE,
                key = key,
                cacheFile = cacheFile,
                scanRunner = { throw UnsatisfiedLinkError("libdexkit.so unavailable") },
            )
            assertNull(first)
            assertNull(DexFeatureCache.readAppDisk(cacheFile, key))

            // 2回目: IOException（一時例外）-> 同じく永続化しない
            val second = DexFeatureCache.resolveAppFeatureWithRunner(
                feature = DexFeatureCache.FEATURE_PLAY_STORE,
                key = key,
                cacheFile = cacheFile,
                scanRunner = { throw IOException("temporary read error") },
            )
            assertNull(second)
            assertNull(DexFeatureCache.readAppDisk(cacheFile, key))

            // 3回目: 正常スキャン成功 -> STATE_READY として永続化され、4回目はスキャン不要でキャッシュヒット
            var scanCalls = 0
            val third = DexFeatureCache.resolveAppFeatureWithRunner(
                feature = DexFeatureCache.FEATURE_PLAY_STORE,
                key = key,
                cacheFile = cacheFile,
                scanRunner = {
                    scanCalls++
                    mapOf("class" to "a.b.CertMatcher", "method" to "matches")
                },
            )
            assertEquals("a.b.CertMatcher", third?.get("class"))
            assertEquals(1, scanCalls)

            DexFeatureCache.clearMemoryCacheForTest()
            val fourth = DexFeatureCache.resolveAppFeatureWithRunner(
                feature = DexFeatureCache.FEATURE_PLAY_STORE,
                key = key,
                cacheFile = cacheFile,
                scanRunner = {
                    scanCalls++
                    mapOf("class" to "should.not.run")
                },
            )
            assertEquals("a.b.CertMatcher", fourth?.get("class"))
            assertEquals(1, scanCalls)

            // 正常完了して null を返した別機能は STATE_MISSING として永続化され、再スキャンしない
            val missingKey = DexFeatureCache.buildAppKey(
                feature = DexFeatureCache.FEATURE_GALAXY_STORE,
                apkPath = "/data/app/base.apk",
                apkLength = 1024L,
                apkLastModified = 100L,
                hostVersionCode = 500L,
                fingerprint = "fp1",
                sdkInt = 36,
                moduleVersion = 28,
            )
            var missingScanCalls = 0
            assertNull(
                DexFeatureCache.resolveAppFeatureWithRunner(
                    feature = DexFeatureCache.FEATURE_GALAXY_STORE,
                    key = missingKey,
                    cacheFile = cacheFile,
                    scanRunner = {
                        missingScanCalls++
                        null
                    },
                ),
            )
            assertEquals(1, missingScanCalls)
            val persistedMissing = DexFeatureCache.readAppDisk(cacheFile, missingKey)
            assertNotNull(persistedMissing)
            assertFalse(persistedMissing!!.ready)

            DexFeatureCache.clearMemoryCacheForTest()
            assertNull(
                DexFeatureCache.resolveAppFeatureWithRunner(
                    feature = DexFeatureCache.FEATURE_GALAXY_STORE,
                    key = missingKey,
                    cacheFile = cacheFile,
                    scanRunner = {
                        missingScanCalls++
                        mapOf("class" to "unexpected")
                    },
                ),
            )
            assertEquals(1, missingScanCalls)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun oneRegistrationSharesApkAndSplitMetadataUntilTheNextRegistration() {
        val directory = Files.createTempDirectory("pic-apk").toFile()
        try {
            val apk = File(directory, "base.apk").apply { writeText("base") }
            val split = File(directory, "split.apk").apply { writeText("split") }
            val target = DexFeatureCache.AppTargetInfo(apk.path, splitSourceDirs = listOf(split.path))
            val registration = DexFeatureCache.Registration(target, null)
            val signature = target.snapshot.signature
            assertTrue(registration.key("first").endsWith(signature))
            split.appendText("changed")
            assertTrue(registration.key("second").endsWith(signature))
            assertNotEquals(signature, target.copy().snapshot.signature)
            apk.appendText("changed")
            assertTrue(registration.key("third").endsWith(signature))
            assertNotEquals(registration.key("third"), DexFeatureCache.Registration(target.copy(), null).key("third"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun dexFeatureCacheKeyIncludesHostVersionFingerprintSdkSchemaAndSplits() {
        val base = DexFeatureCache.buildAppKey(
            feature = DexFeatureCache.FEATURE_PLAY_STORE,
            apkPath = "/data/app/base.apk",
            apkLength = 1000L,
            apkLastModified = 2000L,
            hostVersionCode = 10L,
            splitSourceDirs = listOf("/data/app/split_a.apk"),
            fingerprint = "fp1",
            sdkInt = 36,
            schemaVersion = 2,
            moduleVersion = 28,
        )
        assertNotEquals(
            base,
            DexFeatureCache.buildAppKey(
                feature = DexFeatureCache.FEATURE_PLAY_STORE,
                apkPath = "/data/app/base.apk",
                apkLength = 1000L,
                apkLastModified = 2000L,
                hostVersionCode = 11L,
                splitSourceDirs = listOf("/data/app/split_a.apk"),
                fingerprint = "fp1",
                sdkInt = 36,
                schemaVersion = 2,
                moduleVersion = 28,
            ),
        )
        assertNotEquals(
            base,
            DexFeatureCache.buildAppKey(
                feature = DexFeatureCache.FEATURE_PLAY_STORE,
                apkPath = "/data/app/base.apk",
                apkLength = 1000L,
                apkLastModified = 2000L,
                hostVersionCode = 10L,
                splitSourceDirs = listOf("/data/app/split_a.apk", "/data/app/split_b.apk"),
                fingerprint = "fp1",
                sdkInt = 36,
                schemaVersion = 2,
                moduleVersion = 28,
            ),
        )
        assertNotEquals(
            base,
            DexFeatureCache.buildAppKey(
                feature = DexFeatureCache.FEATURE_PLAY_STORE,
                apkPath = "/data/app/base.apk",
                apkLength = 1000L,
                apkLastModified = 2000L,
                hostVersionCode = 10L,
                splitSourceDirs = listOf("/data/app/split_a.apk"),
                fingerprint = "fp2",
                sdkInt = 36,
                schemaVersion = 2,
                moduleVersion = 28,
            ),
        )
        assertNotEquals(
            base,
            DexFeatureCache.buildAppKey(
                feature = DexFeatureCache.FEATURE_PLAY_STORE,
                apkPath = "/data/app/base.apk",
                apkLength = 1000L,
                apkLastModified = 2000L,
                hostVersionCode = 10L,
                splitSourceDirs = listOf("/data/app/split_a.apk"),
                fingerprint = "fp1",
                sdkInt = 37,
                schemaVersion = 2,
                moduleVersion = 28,
            ),
        )
        assertNotEquals(
            base,
            DexFeatureCache.buildAppKey(
                feature = DexFeatureCache.FEATURE_PLAY_STORE,
                apkPath = "/data/app/base.apk",
                apkLength = 1000L,
                apkLastModified = 2000L,
                hostVersionCode = 10L,
                splitSourceDirs = listOf("/data/app/split_a.apk"),
                fingerprint = "fp1",
                sdkInt = 36,
                schemaVersion = 3,
                moduleVersion = 28,
            ),
        )
    }

    @Test
    fun dexFeatureCacheEncodesValidatesAndCommitsSystemFeatures() {
        val encoded = DexFeatureCache.encode(
            ready = true,
            bindings = mapOf(
                "class" to "com.android.server.pm.InstallPackageHelper",
                "method" to "preparePackage",
            ),
        )
        val decoded = DexFeatureCache.decode(encoded)
        assertNotNull(decoded)
        assertTrue(decoded!!.ready)
        assertEquals("preparePackage", decoded.bindings["method"])

        val expectedSig = DexFeatureCache.buildSystemSignature(
            jarLength = 50000L,
            jarLastModified = 123456L,
            fingerprint = "fp1",
            sdkInt = 36,
            moduleVersion = 28,
        )
        val hit = DexFeatureCache.readSystemFeatureFromValues(expectedSig, expectedSig, encoded)
        assertEquals("preparePackage", hit["method"])

        val miss = DexFeatureCache.readSystemFeatureFromValues("stale", expectedSig, encoded)
        assertTrue(miss.isEmpty())

        // RemotePreferences 書込が apply() ではなく commit() で同期実行されることを検証
        val fakePrefs = FakeSharedPreferences()
        val committed = DexFeatureCache.writeSystemFeaturesToPrefs(
            prefs = fakePrefs,
            signature = expectedSig,
            results = mapOf(
                DexFeatureCache.FEATURE_PM_LOW_TARGET to mapOf(
                    "class" to "com.android.server.pm.InstallPackageHelper",
                    "method" to "preparePackage",
                ),
                DexFeatureCache.FEATURE_PM_DOWNGRADE to null,
            ),
        )
        assertTrue(committed)
        assertEquals(1, fakePrefs.commitCount)
        assertEquals(0, fakePrefs.applyCount)
        assertEquals(expectedSig, fakePrefs.getString("system_signature", null))
        assertNotNull(fakePrefs.getString("feature.${DexFeatureCache.FEATURE_PM_LOW_TARGET}", null))
        assertNull(fakePrefs.getString("feature.${DexFeatureCache.FEATURE_PM_DOWNGRADE}", null))
    }

    @Test
    fun guardStatusStoreFiltersBlockedHostsAndProviderValidatesCallers() {
        val entries = listOf(
            GuardStatusStore.Entry(
                host = GuardStatusStore.HOST_SYSTEM_SERVER,
                processName = "system_server",
                blocked = true,
                strikes = 3,
                moduleVersion = 28,
                resetEpoch = 100L,
                updatedAt = 1000L,
            ),
            GuardStatusStore.Entry(
                host = GuardStatusStore.HOST_PLAY_STORE,
                processName = "com.android.vending",
                blocked = true,
                strikes = 3,
                moduleVersion = 27, // 旧バージョンのブロックは除外される
                resetEpoch = 100L,
                updatedAt = 1000L,
            ),
            GuardStatusStore.Entry(
                host = GuardStatusStore.HOST_GALAXY_STORE,
                processName = "com.sec.android.app.samsungapps",
                blocked = false,
                strikes = 0,
                moduleVersion = 28,
                resetEpoch = 100L,
                updatedAt = 1000L,
            ),
        )
        // エンコード・デコード往復確認
        val roundTripped = GuardStatusStore.decodeEntry(GuardStatusStore.encodeEntry(entries[0]))
        assertEquals(entries[0], roundTripped)

        // モジュール版 28 / resetEpoch 100 では system_server のみブロック中として表示
        assertEquals(
            listOf(GuardStatusStore.HOST_SYSTEM_SERVER),
            GuardStatusStore.filterActiveBlockedHosts(entries, currentModuleVersion = 28, currentResetEpoch = 100L),
        )
        // リセットエポックが進むとブロック一覧から解消される
        assertTrue(
            GuardStatusStore.filterActiveBlockedHosts(entries, currentModuleVersion = 28, currentResetEpoch = 200L)
                .isEmpty(),
        )

        // GuardStatusProvider の呼び出し元 UID/パッケージ認可チェック
        assertTrue(
            GuardStatusProvider.isCallerAuthorized(
                callingUid = Process.SYSTEM_UID,
                callerPackages = setOf("android"),
                host = GuardStatusStore.HOST_SYSTEM_SERVER,
            ),
        )
        assertFalse(
            GuardStatusProvider.isCallerAuthorized(
                callingUid = 10123,
                callerPackages = setOf("com.example.untrusted"),
                host = GuardStatusStore.HOST_SYSTEM_SERVER,
            ),
        )
        assertTrue(
            GuardStatusProvider.isCallerAuthorized(
                callingUid = 10200,
                callerPackages = setOf(GuardStatusStore.HOST_PLAY_STORE),
                host = GuardStatusStore.HOST_PLAY_STORE,
            ),
        )
        assertFalse(
            GuardStatusProvider.isCallerAuthorized(
                callingUid = 10201,
                callerPackages = setOf("com.example.spoof"),
                host = GuardStatusStore.HOST_PLAY_STORE,
            ),
        )
    }

    private fun createTestApkWithLib(dest: File, entryName: String, method: Int) {
        val payload = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())
        ZipOutputStream(FileOutputStream(dest)).use { zos ->
            val entry = ZipEntry(entryName)
            entry.method = method
            if (method == ZipEntry.STORED) {
                entry.size = payload.size.toLong()
                entry.compressedSize = payload.size.toLong()
                val crc = CRC32().apply { update(payload) }
                entry.crc = crc.value
            }
            zos.putNextEntry(entry)
            zos.write(payload)
            zos.closeEntry()
        }
    }

    /** SharedPreferences の commit() / apply() 呼び出し回数を検証するテスト用フェイク実装。 */
    private class FakeSharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()
        var commitCount = 0
        var applyCount = 0

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            data[key] as? MutableSet<String> ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = LinkedHashSet<String>()
            private var cleared = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { cleared = true }

            private fun flush() {
                if (cleared) data.clear()
                removals.forEach { data.remove(it) }
                data.putAll(pending)
            }

            override fun commit(): Boolean {
                commitCount++
                flush()
                return true
            }

            override fun apply() {
                applyCount++
                flush()
            }
        }
    }
}
