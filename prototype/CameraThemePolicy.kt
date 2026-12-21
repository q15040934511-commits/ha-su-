package com.xpanmode.app.prototype

/** Four presentation themes; this policy contains no View/layout mutations. */
enum class CameraThemePolicy(
    val key: String,
    val title: String,
    val description: String,
    val dark: Boolean,
    val minimal: Boolean,
    val borderless: Boolean,
    val surfaceTint: Int,
    val edgeColor: Int,
    val primaryText: Int,
    val secondaryText: Int,
    val accent: Int
) {
    BLACK_COMPLEX(
        "black_complex", "黑色繁复", "深色磨砂，保留层次，降低科技装饰",
        true, false, false, 0xA9151719.toInt(), 0x45FFFFFF, 0xFFF5F5F4.toInt(),
        0xFFB8B9BC.toInt(), 0xFFE2E3E4.toInt()
    ),
    WHITE_COMPLEX(
        "white_complex", "白色繁复", "中性白磨砂，柔和、清晰、环境感知",
        false, false, false, 0xB9F4F5F6.toInt(), 0xA5FFFFFF.toInt(), 0xFF242629.toInt(),
        0xFF6D7278.toInt(), 0xFF56616A.toInt()
    ),
    MINIMAL_BLACK(
        "minimal_black", "极简黑色", "纯黑与低装饰，保持高可读性",
        true, true, false, 0xD20A0B0D.toInt(), 0x00000000, 0xFFF7F7F7.toInt(),
        0xFF9B9DA2.toInt(), 0xFFD8DADD.toInt()
    ),
    BORDERLESS(
        "borderless", "无框主题", "去除取景框装饰，保留原有控件",
        false, true, true, 0xAEE9ECEF.toInt(), 0x55FFFFFF, 0xFF22262B.toInt(),
        0xFF68717A.toInt(), 0xFF59636C.toInt()
    );

    companion object {
        fun fromKey(key: String?): CameraThemePolicy =
            values().firstOrNull { it.key == key } ?: WHITE_COMPLEX
    }
}
