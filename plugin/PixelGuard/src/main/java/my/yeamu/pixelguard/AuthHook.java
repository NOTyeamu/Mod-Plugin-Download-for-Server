package my.yeamu.pixelguard;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;

/**
 * Связка с PixelAuth без жёсткой зависимости. Пока игрок не вошёл в аккаунт, PixelGuard ничего ему
 * не показывает и не открывает: иначе серое окно сундука, вопросы о запросах или плашки территории
 * перекрывали окно входа PixelAuth.
 */
final class AuthHook {

    private static Method isAuthenticated;
    private static boolean resolved;

    private AuthHook() {}

    static boolean authed(Player p) {
        if (!resolved) {
            resolved = true;
            try {
                if (Bukkit.getPluginManager().getPlugin("PixelAuth") != null) {
                    isAuthenticated = Class.forName("my.yeamu.pixelauth.api.PixelAuthAPI")
                            .getMethod("isAuthenticated", Player.class);
                }
            } catch (Throwable ignored) {
                isAuthenticated = null;
            }
        }
        if (isAuthenticated == null) return true;
        try {
            return (Boolean) isAuthenticated.invoke(null, p);
        } catch (Throwable t) {
            return true;
        }
    }
}
