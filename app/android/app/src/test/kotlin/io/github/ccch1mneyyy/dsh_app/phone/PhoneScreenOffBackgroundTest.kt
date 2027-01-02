package io.github.ccch1mneyyy.dsh_app.phone

import io.github.ccch1mneyyy.dsh_app.phone.a11y.Box
import io.github.ccch1mneyyy.dsh_app.phone.a11y.ScreenFormat
import io.github.ccch1mneyyy.dsh_app.phone.a11y.ScreenInput
import io.github.ccch1mneyyy.dsh_app.phone.a11y.UiNode
import io.github.ccch1mneyyy.dsh_app.phone.a11y.UiWindow
import io.github.ccch1mneyyy.dsh_app.phone.a11y.WindowKind
import io.github.ccch1mneyyy.dsh_app.phone.runtime.RuntimeFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class PhoneScreenOffBackgroundTest {

    private open class FakeDriver(override val screen: PhoneScreen) : PhoneDriver {
        private var counter = 0
        private val frames = mutableMapOf<String, RuntimeFrame>()
        var currentPkg: String? = "example.notes"
        var performed = 0

        override fun availability() = Availability(true)
        override fun foregroundPackage(): String? = currentPkg

        override fun open(target: PhoneAppIdentity): ActionResult {
            currentPkg = target.packageName
            val snap = nextSnapshot(target.packageName)
            return ActionResult(true, "已在后台屏打开 ${target.packageName}", screen = snap, backgroundOpenConfirmed = true)
        }

        override fun observe(detail: Boolean, image: Boolean): ScreenSnapshot =
            nextSnapshot(currentPkg ?: "example.notes")

        override fun runtimeFrame(screenId: String): RuntimeFrame? = frames[screenId]

        override fun target(screenId: String, elementId: Int): TargetInfo? =
            if (elementId == 1) TargetInfo(screenId, 1, "按钮", "保存", currentPkg, "Notes", false, false, false)
            else null

        override fun perform(action: PhoneAction): ActionResult {
            performed++
            return ActionResult(true, "已执行", screen = nextSnapshot(currentPkg ?: "example.notes"))
        }

        override fun collect(
            screenId: String,
            listElementId: Int,
            maxPages: Int,
            until: String?,
        ): CollectResult =
            CollectResult(listOf("条目一", "条目二"), 1, "到底了", nextSnapshot(currentPkg ?: "example.notes"))

        private fun nextSnapshot(pkg: String): ScreenSnapshot {
            val id = "${screen.prefix}${++counter}"
            val bounds = Box(0, 0, 400, 800)
            val button = UiNode(
                ref = 1,
                className = "android.widget.Button",
                text = "保存",
                clickable = true,
                bounds = Box(0, 10, 300, 50),
            )
            val root = UiNode(bounds = bounds, children = listOf(button))
            val windows = listOf(UiWindow(1, WindowKind.APP, pkg, null, bounds, root))
            val formatted = ScreenFormat.format(ScreenInput(id, "Notes", pkg, 400, 800, false, windows, captureComplete = true))
            val snap = ScreenSnapshot(
                id = id,
                text = formatted.text,
                appLabel = "Notes",
                packageName = pkg,
                readPackages = setOf(pkg),
            )
            frames[id] = RuntimeFrame(
                snapshot = snap,
                formatted = formatted,
                observationKeys = formatted.elements.map { it.observationKey },
                complete = true,
            )
            return snap
        }
    }

    @Test fun backgroundVirtualDisplayToolsAndPlansOperateWhileDeviceIsLocked() {
        val locked = true
        val mainDriver = FakeDriver(PhoneScreen.MAIN)
        val bgDriver = FakeDriver(PhoneScreen.BACKGROUND)
        val appEntry = AppEntry("Notes", PhoneAppIdentity("example.notes", 10123))
        val system = object : SystemApi {
            override fun apps() = listOf(appEntry)
            override fun isInstalled(pkg: String) = pkg == appEntry.packageName
            override fun prepareLaunch(app: AppEntry): Either<String, SystemLaunch> =
                Either.Right(TestSystemLaunch(SystemTarget.Known(app), packageName = app.packageName))
            override fun prepareUrl(url: String): Either<String, SystemLaunch> =
                Either.Right(TestSystemLaunch(SystemTarget.Known(appEntry), "url", packageName = appEntry.packageName))
            override fun prepareIntent(spec: IntentSpec, selectedApp: AppEntry?): Either<String, SystemLaunch> =
                Either.Right(TestSystemLaunch(SystemTarget.Known(appEntry), "intent", spec, appEntry.packageName))
            override fun launch(plan: SystemLaunch, dispatch: PhoneTasks.SystemDispatch) =
                SysResult(dispatch.commitStart(), "launched", plan.target)
            override fun notify(title: String, text: String) = SysResult(true, "ok")
            override fun clipboardSet(text: String) = SysResult(true, "ok")
            override fun clipboardGet() = SysResult(true, "clip")
            override fun calendarList(start: java.time.LocalDate, until: java.time.LocalDate, zone: ZoneId) =
                SysResult(true, "none")
        }
        val env = object : PhoneEnv {
            override fun enabled() = true
            override fun policies() = PhonePolicies(confirmMode = ConfirmMode.ALWAYS)
            override fun isLocked() = locked
            override fun gate(): UserGate? = null
            override fun driver(screen: PhoneScreen) = if (screen == PhoneScreen.BACKGROUND) bgDriver else mainDriver
            override fun a11yState() = A11yState.CONNECTED
            override fun backgroundUnavailable() = "bg unavailable"
            override fun system() = system
            override fun zone(): ZoneId = ZoneId.of("UTC")
            override fun notifyFix(kind: String) = Unit
        }
        val tasks = PhoneTasks()
        val core = PhoneCore(env, tasks, ActionLog())

        // Main-screen calls remain strictly blocked while locked/screen-off.
        val mainScreen = core.call(PhoneToolCatalog.SCREEN, mapOf("background" to false))
        assertTrue(mainScreen.isError)
        assertEquals("refused:locked", core.log.last()?.decision)

        val mainOpen = core.call(PhoneToolCatalog.OPEN, mapOf("app" to "example.notes", "background" to false))
        assertTrue(mainOpen.isError)
        assertEquals("refused:locked", core.log.last()?.decision)

        // Background virtual-display open, screen read, tap, collect, key, and run plan succeed while locked.
        val bgOpen = core.call(PhoneToolCatalog.OPEN, mapOf("app" to "example.notes", "background" to true))
        assertFalse(bgOpen.text, bgOpen.isError)

        val bgRead = core.call(PhoneToolCatalog.SCREEN, mapOf("background" to true))
        assertFalse(bgRead.text, bgRead.isError)
        assertTrue(bgRead.text.contains("b2"))

        val bgTap = core.call(PhoneToolCatalog.TAP, mapOf("screen" to "b2", "id" to 1))
        assertFalse(bgTap.text, bgTap.isError)
        assertEquals(1, bgDriver.performed)

        val bgKey = core.call(PhoneToolCatalog.KEY, mapOf("screen" to "b3", "key" to "back"))
        assertFalse(bgKey.text, bgKey.isError)
        assertEquals(2, bgDriver.performed)

        val bgCollect = core.call(PhoneToolCatalog.COLLECT, mapOf("screen" to "b4", "list" to 1))
        assertFalse(bgCollect.text, bgCollect.isError)
        assertTrue(bgCollect.text.contains("条目一"))

        val bgPlan = core.call(
            PhoneToolCatalog.RUN,
            mapOf(
                "screen" to "background",
                "steps" to listOf(
                    mapOf("do" to "open", "app" to "example.notes"),
                    mapOf("do" to "tap", "on" to mapOf("text" to "保存")),
                ),
            ),
        )
        assertFalse(bgPlan.text, bgPlan.isError)

        val mainPlan = core.call(
            PhoneToolCatalog.RUN,
            mapOf(
                "screen" to "main",
                "steps" to listOf(mapOf("do" to "key", "key" to "back")),
            ),
        )
        assertTrue(mainPlan.isError)
        assertTrue(mainPlan.text.contains("锁"))
    }

    @Test fun screenOffStopsMainScreenTasksWhileKeepingActiveAndParkedBackgroundDisplaysAlive() {
        val clock = AtomicLong(1_000L)
        val ids = AtomicLong(1L)
        val pool = Executors.newCachedThreadPool()
        val mainEntered = CountDownLatch(1)
        val mainRelease = CountDownLatch(1)
        val bgEntered = CountDownLatch(1)
        val bgHold = CountDownLatch(1)
        val releasedTaskIds = mutableListOf<Long>()
        var locked = false

        try {
            fun makeEnv(slowBackground: Boolean = false): PhoneEnv = object : PhoneEnv {
                val main = object : FakeDriver(PhoneScreen.MAIN) {
                    override fun observe(detail: Boolean, image: Boolean): ScreenSnapshot {
                        mainEntered.countDown()
                        try {
                            mainRelease.await(5, TimeUnit.SECONDS)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw InterruptedException()
                        }
                        return super.observe(detail, image)
                    }
                }
                val bg = if (slowBackground) {
                    object : FakeDriver(PhoneScreen.BACKGROUND) {
                        override fun observe(detail: Boolean, image: Boolean): ScreenSnapshot {
                            bgEntered.countDown()
                            bgHold.await(5, TimeUnit.SECONDS)
                            return super.observe(detail, image)
                        }
                    }
                } else FakeDriver(PhoneScreen.BACKGROUND)

                override fun enabled() = true
                override fun policies() = PhonePolicies(confirmMode = ConfirmMode.ALWAYS)
                override fun isLocked() = locked
                override fun gate(): UserGate? = null
                override fun driver(screen: PhoneScreen) = if (screen == PhoneScreen.BACKGROUND) bg else main
                override fun a11yState() = A11yState.CONNECTED
                override fun backgroundUnavailable() = "bg unavailable"
                override fun system(): SystemApi = object : SystemApi {
                    override fun apps() = emptyList<AppEntry>()
                    override fun isInstalled(pkg: String) = false
                    override fun prepareLaunch(app: AppEntry): Either<String, SystemLaunch> = Either.Left("none")
                    override fun prepareUrl(url: String): Either<String, SystemLaunch> = Either.Left("none")
                    override fun prepareIntent(spec: IntentSpec, selectedApp: AppEntry?): Either<String, SystemLaunch> = Either.Left("none")
                    override fun launch(plan: SystemLaunch, dispatch: PhoneTasks.SystemDispatch) = SysResult(false, "none")
                    override fun notify(title: String, text: String) = SysResult(true, "ok")
                    override fun clipboardSet(text: String) = SysResult(true, "ok")
                    override fun clipboardGet() = SysResult(true, "ok")
                    override fun calendarList(start: java.time.LocalDate, until: java.time.LocalDate, zone: ZoneId) =
                        SysResult(true, "ok")
                }
                override fun zone(): ZoneId = ZoneId.of("UTC")
                override fun notifyFix(kind: String) = Unit
            }

            val legacyTasks = PhoneTasks(clock = clock::get, idSource = ids::getAndIncrement)
            val legacyCore = PhoneCore(makeEnv(), legacyTasks, ActionLog())
            val sessions = PhoneTaskSessions(
                clock = clock::get,
                idSource = ids::getAndIncrement,
                create = { t, sid -> PhoneCore(makeEnv(slowBackground = sid == "active-bg"), t, ActionLog()) },
                legacyTasks = legacyTasks,
                legacyCore = legacyCore,
                settleResources = { synchronized(releasedTaskIds) { releasedTaskIds += it } },
                backgroundCapacity = { 3 },
                recoveryReady = { true },
                parkScreen = { true },
            )

            // 1. Create a parked background virtual display.
            val parkedAdm = sessions.admit(PhoneCaller("parked", "r1", "c1", runLifecycle = 1))
            assertFalse(sessions.run(parkedAdm, PhoneToolCatalog.SCREEN, mapOf("background" to true)).isError)
            val parkedTaskId = checkNotNull(parkedAdm.task).tasks.snapshot().id
            sessions.settleEnd(checkNotNull(sessions.admitEnd("parked", "r1", "completed")))
            assertNotNull(sessions.parkedDisplay(parkedTaskId))

            // 2. Run an active MAIN screen call and an active BACKGROUND screen call concurrently.
            val mainFuture = pool.submit<ToolOutput> {
                val adm = sessions.admit(PhoneCaller("active-main", "r1", "c1", runLifecycle = 1))
                sessions.run(adm, PhoneToolCatalog.SCREEN, mapOf("background" to false))
            }
            val bgFuture = pool.submit<ToolOutput> {
                val adm = sessions.admit(PhoneCaller("active-bg", "r1", "c1", runLifecycle = 1))
                sessions.run(adm, PhoneToolCatalog.SCREEN, mapOf("background" to true))
            }

            assertTrue(mainEntered.await(5, TimeUnit.SECONDS))
            assertTrue(bgEntered.await(5, TimeUnit.SECONDS))

            // 3. Physical screen turns off!
            locked = true
            sessions.stopMainScreenTasks("熄屏", PhoneTasks.StopSource.SCREEN_OFF)
            mainRelease.countDown()
            bgHold.countDown()

            val mainOut = mainFuture.get(5, TimeUnit.SECONDS)
            val bgOut = bgFuture.get(5, TimeUnit.SECONDS)

            assertTrue(mainOut.text, mainOut.isError)
            assertFalse(bgOut.text, bgOut.isError)
            assertNotNull(sessions.parkedDisplay(parkedTaskId))

            // 4. Subsequent background call in "active-bg" while still locked also succeeds.
            val nextBg = sessions.admit(PhoneCaller("active-bg", "r1", "c2", runLifecycle = 1))
            val followOut = sessions.run(nextBg, PhoneToolCatalog.SCREEN, mapOf("background" to true))
            assertFalse(followOut.text, followOut.isError)
        } finally {
            mainRelease.countDown()
            bgHold.countDown()
            pool.shutdownNow()
        }
    }
}
