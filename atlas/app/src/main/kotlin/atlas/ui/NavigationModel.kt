package atlas.ui

enum class DesktopPage(val label: String) {
    QUESTIONS("题库"),
    PLAN("计划"),
    BUGS("Bug"),
    TOOLS("工具"),
    SETTINGS("设置");

    companion object {
        val tabs = listOf(QUESTIONS, PLAN, BUGS, TOOLS)
        val start = QUESTIONS
    }
}
