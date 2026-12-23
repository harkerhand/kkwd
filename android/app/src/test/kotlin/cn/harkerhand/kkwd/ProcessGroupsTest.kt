package cn.harkerhand.kkwd

import cn.harkerhand.kkwd.protocol.ProcessInfo
import cn.harkerhand.kkwd.data.AppSettings
import org.junit.Assert.*
import org.junit.Test

class ProcessGroupsTest {
    private fun app(pid: Long, parent: Long? = null, name: String = "app.exe") = ProcessInfo(
        pid, pid * 10, parent, name, "C:/Tools/$name", "Run", 10f, 100, 100, 0, 0, "Alice"
    )

    @Test fun nestedChildrenCountOnceAndSortByTotals() {
        val root = app(1)
        val child = app(2, 1)
        val leaf = app(3, 2)
        val separate = app(4).copy(cpuUsage = 20f, memory = 200)
        val snapshot = listOf(leaf, separate, child, root)
        val groups = groupProcesses(snapshot)
        assertEquals(listOf(root, child, leaf), groups.members[root.identity])
        for (sort in listOf(SortKey.Cpu, SortKey.Memory)) {
            val state = MainUiState(processFilter = ProcessFilter(sort = sort)).withSnapshot(snapshot)
            assertEquals(listOf(root.copy(cpuUsage = 30f, memory = 300), separate), state.processes)
            assertEquals(snapshot, state.snapshot)
            assertTrue(state.withSnapshot(listOf(root, separate)).groups.members.isEmpty())
        }
    }

    @Test fun serviceHostsGroupAcrossAccountsWithoutSwallowingLookalikes() {
        val first = app(1, name = "svchost.exe").copy(windowsComponent = true, displayName = "DNS 客户端")
        val other = first.copy(pid = 2, user = "SYSTEM", creationTime = 20, displayName = "Windows 更新")
        val unknown = other.copy(pid = 3, creationTime = 0)
        val lookalike = app(4, name = "svchost.exe")
        val rows = listOf(other, first, unknown, lookalike)
        val state = MainUiState().withSnapshot(rows)
        assertEquals(2, state.processes.size)
        assertEquals(listOf(first, other), state.groups.members[first.identity])
        assertEquals(200L, state.processes.first().memory)
        assertEquals(3, state.copy(processFilter = ProcessFilter(showHidden = true))
            .withSnapshot().groups.members[first.identity]?.size)
        assertEquals(listOf(lookalike), state.copy(settings = AppSettings(hideSystemProcesses = true))
            .withSnapshot().processes)
        assertEquals("服务主机", state.copy(processFilter = ProcessFilter(search = "更新"))
            .withSnapshot().processes.single().displayName)
    }

    @Test fun systemFilterKeepsToolsAndUserChildren() {
        val parent = app(1, name = "taskhostw.exe").copy(windowsComponent = true)
        val tool = app(2, name = "PowerShell.exe").copy(windowsComponent = true)
        val child = app(3, 1).copy(displayName = "编辑器")
        val state = MainUiState(settings = AppSettings(hideSystemProcesses = true))
            .withSnapshot(listOf(parent, tool, child))
        assertEquals(listOf(tool, child), state.processes)
        assertEquals(3, state.snapshot.size)
        for (query in listOf("编辑器", "app.exe")) {
            assertEquals(child, state.copy(processFilter = ProcessFilter(search = query)).withSnapshot().processes.single())
        }
    }

    @Test fun ambiguousRelationshipsStaySeparate() {
        val rows = listOf(app(1), app(2, 1).copy(user = "Bob"), app(3, 1).copy(user = null),
            app(4, 1).copy(exe = "D:/Tools/app.exe"), app(5, 1).copy(creationTime = 0),
            app(6, 7), app(7), app(8, 99))
        assertEquals(rows, groupProcesses(rows).rows)
        for (host in listOf("python.exe", "python3.12.exe", "java.exe", "javaw.exe", "node.exe")) {
            val tasks = listOf(app(1, name = host), app(2, 1, host))
            assertEquals(tasks, groupProcesses(tasks).rows)
        }
    }
}
