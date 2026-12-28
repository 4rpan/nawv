package nawv.data.local

enum class ThemeMode(val label: String) {
    DARK("Dark"),
    LIGHT("Light"),
    SYSTEM("System")
}

enum class MetroAccent(val label: String, val hex: Long) {
    COBALT("GitHub Blue", 0xFF1F6FEB),
    EMERALD("Primer Green", 0xFF238636),
    CYAN("Sky Blue", 0xFF58A6FF),
    AMBER("Amber Gold", 0xFFD29922),
    CRIMSON("Coral Red", 0xFFF85149)
}
