// 进程收藏：按可执行文件名做包含匹配。
//
// 收藏关键词保存在 DataStore，查询时把关键词一起发给服务端，
// 由服务端在排序前把命中的进程置顶，保证分页后仍然显示在最前面。

package cn.harkerhand.kkwd

import cn.harkerhand.kkwd.protocol.ProcessInfo

/** 取进程的可执行文件名；没有 exe 路径时退回进程名。 */
fun executableFileName(process: ProcessInfo): String {
    val path = process.exe?.takeIf { it.isNotBlank() } ?: return process.name
    return path
        .substringAfterLast('\\')
        .substringAfterLast('/')
        .ifBlank { process.name }
}

/** 进程是否命中任意收藏关键词（不区分大小写的包含匹配）。 */
fun ProcessInfo.matchesFavorite(favorites: List<String>): Boolean {
    if (favorites.isEmpty()) return false
    val name = executableFileName(this)
    return favorites.any { keyword ->
        keyword.isNotBlank() && name.contains(keyword, ignoreCase = true)
    }
}
