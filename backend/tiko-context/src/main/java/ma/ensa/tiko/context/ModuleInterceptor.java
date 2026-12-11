package ma.ensa.tiko.context;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Applies {@link Module} before the handler runs: the endpoint's module must be in the caller's
 * plan (signed context), else 403 MODULE_LOCKED. An endpoint without a caller (public path) has
 * no module to check; the discovery tests make sure such endpoints declare NONE.
 */
public class ModuleInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod method) {
            Module module = method.getMethodAnnotation(Module.class);
            if (module != null && !Module.NONE.equals(module.value())) {
                TenantContextHolder.require().requireModule(module.value());
            }
        }
        return true;
    }
}
