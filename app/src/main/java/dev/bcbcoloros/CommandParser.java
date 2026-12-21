package dev.bcbcoloros;

import java.util.Locale;

/** 把手环回复的文本解析成操作。精确匹配优先，其次取“包含的最长关键词”。 */
final class CommandParser {
    private CommandParser() {}

    private static final String[][] COMMANDS = {
            {"免打扰", Constants.OP_TOGGLE_DND},
            {"勿扰", Constants.OP_TOGGLE_DND},
            {"开启免打扰", Constants.OP_DND_ON},
            {"开启勿扰", Constants.OP_DND_ON},
            {"关闭免打扰", Constants.OP_DND_OFF},
            {"关闭勿扰", Constants.OP_DND_OFF},
            {"热点", Constants.OP_TOGGLE_HOTSPOT},
            {"开启热点", Constants.OP_HOTSPOT_ON},
            {"关闭热点", Constants.OP_HOTSPOT_OFF},
    };

    /**
     * @param requireHash true 时只处理以 # 开头的文本（用于普通通知的快捷回复，避免误拦截正常回复）
     * @return 操作名；不是指令则返回 null
     */
    static String parse(String text, boolean requireHash) {
        if (text == null) return null;
        String t = text.trim();
        if (t.isEmpty()) return null;
        if (t.startsWith("#") || t.startsWith("＃")) {
            t = t.substring(1).trim();
        } else if (requireHash) {
            return null;
        }
        String lower = t.toLowerCase(Locale.ROOT);
        for (String[] c : COMMANDS) {
            if (lower.equals(c[0])) return c[1];
        }
        String best = null;
        int bestLen = 0;
        for (String[] c : COMMANDS) {
            if (lower.contains(c[0]) && c[0].length() > bestLen) {
                best = c[1];
                bestLen = c[0].length();
            }
        }
        return best;
    }
}
