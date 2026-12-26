package com.non.chain.agent;

/**
 * 框架级固定公开拒绝异常：只携带公开拒绝码与固定安全提示，不附加宿主异常 cause，
 * 不携带私有诊断、参数、身份或资源句柄。
 */
public final class ToolAuthorizationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public static final String CODE_DENIED = "TOOL_DENIED";
    public static final String CODE_NOT_AVAILABLE = "TOOL_NOT_AVAILABLE";
    public static final String CODE_TARGET_NOT_ALLOWED = "TOOL_TARGET_NOT_ALLOWED";
    public static final String CODE_TARGET_NOT_FOUND = "TOOL_TARGET_NOT_FOUND";
    public static final String CODE_AUTH_ERROR = "TOOL_AUTH_ERROR";

    private final String publicCode;

    private ToolAuthorizationException(String publicCode) {
        super(formatDenial(publicCode));
        this.publicCode = isPublicCode(publicCode) ? publicCode : CODE_DENIED;
    }

    private static boolean isPublicCode(String code) {
        return CODE_DENIED.equals(code)
                || CODE_NOT_AVAILABLE.equals(code)
                || CODE_TARGET_NOT_ALLOWED.equals(code)
                || CODE_TARGET_NOT_FOUND.equals(code)
                || CODE_AUTH_ERROR.equals(code);
    }

    public static ToolAuthorizationException denied(String publicCode) {
        return new ToolAuthorizationException(publicCode);
    }

    /** 固定公开码对应的安全提示；不含任何宿主文案或动态值。 */
    public static String safeHint(String publicCode) {
        if (CODE_NOT_AVAILABLE.equals(publicCode)) {
            return "工具不可用";
        }
        if (CODE_TARGET_NOT_ALLOWED.equals(publicCode)) {
            return "委派目标不允许";
        }
        if (CODE_TARGET_NOT_FOUND.equals(publicCode)) {
            return "委派目标不存在";
        }
        if (CODE_AUTH_ERROR.equals(publicCode)) {
            return "工具授权检查失败";
        }
        return "工具权限不足";
    }

    public static String formatDenial(String publicCode) {
        String code = isPublicCode(publicCode) ? publicCode : CODE_DENIED;
        return "[TOOL_DENIED] " + code + ": " + safeHint(code);
    }

    public String publicCode() {
        return publicCode;
    }
}
