package ru.whisperrig

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import ru.whisperrig.data.DashboardData
import ru.whisperrig.data.DispatcherSectionDto
import ru.whisperrig.data.JarvisSectionDto
import ru.whisperrig.data.JobDto
import ru.whisperrig.data.MetricsDto
import ru.whisperrig.data.OpenCodeSectionDto
import ru.whisperrig.data.ProblemsDto
import ru.whisperrig.data.SectionDto
import ru.whisperrig.data.SectionsDto

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatcher: TestDispatcher = UnconfinedTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}

fun sampleDashboard(
    generatedAt: String = "2026-12-27T01:07:00+07:00",
    cpuPercent: Double? = 12.5,
): DashboardData = DashboardData(
    generatedAt = generatedAt,
    metrics = MetricsDto(cpuPercent = cpuPercent, uptimeSeconds = 12_540),
    sections = SectionsDto(
        docker = SectionDto(status = "ok", summary = "Контейнеров: 10, запущено: 10"),
        dispatcher = DispatcherSectionDto(
            status = "ok",
            summary = "Сервис: active · В работе: WR-7 (developer)",
            activeJobs = listOf(
                JobDto(
                    issue = "WR-7",
                    role = "developer",
                    project = "WhisperRig",
                    agent = "alice-developer",
                    user = "Alice",
                    startedAt = 1_798_313_918_109,
                ),
            ),
            lastJob = JobDto(issue = "WR-6", role = "reviewer", outcome = "success"),
        ),
        jarvis = JarvisSectionDto(status = "ok", summary = "Сервис: active"),
        opencode = OpenCodeSectionDto(status = "ok", summary = "Экземпляры OpenCode: alice — active"),
        youtrack = SectionDto(status = "ok", summary = "Контейнер: running"),
    ),
    problems = ProblemsDto(count = 0, items = emptyList()),
)
