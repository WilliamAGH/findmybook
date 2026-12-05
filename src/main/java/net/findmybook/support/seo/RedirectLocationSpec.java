package net.findmybook.support.seo;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Accumulates a redirect route template together with the raw values its placeholders expand to,
 * so controllers declare the target without assembling variable maps themselves.
 */
public final class RedirectLocationSpec {

    private final UriComponentsBuilder routeTemplate;
    private final Map<String, String> uriVariables = new LinkedHashMap<>();

    private RedirectLocationSpec(UriComponentsBuilder routeTemplate) {
        this.routeTemplate = routeTemplate;
    }

    /**
     * Starts a redirect specification at a route-relative path.
     *
     * @param path route-relative path such as {@code /search}
     * @return a specification with no placeholders yet
     */
    public static RedirectLocationSpec forPath(String path) {
        return new RedirectLocationSpec(UriComponentsBuilder.fromPath(path));
    }

    /**
     * Appends a path segment whose raw value is encoded when the location is built.
     *
     * @param variableName placeholder name
     * @param rawValue unencoded segment value
     * @return this specification
     */
    public RedirectLocationSpec pathSegment(String variableName, String rawValue) {
        routeTemplate.pathSegment("{" + variableName + "}");
        uriVariables.put(variableName, rawValue);
        return this;
    }

    /**
     * Appends a query parameter whose raw value is encoded when the location is built.
     *
     * @param name query parameter name, also used as the placeholder name
     * @param rawValue unencoded parameter value
     * @return this specification
     */
    public RedirectLocationSpec query(String name, String rawValue) {
        routeTemplate.queryParam(name, "{" + name + "}");
        uriVariables.put(name, rawValue);
        return this;
    }

    /**
     * Appends a query parameter only when its value contains text.
     *
     * @param name query parameter name, also used as the placeholder name
     * @param rawValue unencoded parameter value, possibly null or blank
     * @return this specification
     */
    public RedirectLocationSpec queryIfPresent(String name, String rawValue) {
        return StringUtils.hasText(rawValue) ? query(name, rawValue) : this;
    }

    UriComponentsBuilder routeTemplate() {
        return routeTemplate;
    }

    Map<String, String> uriVariables() {
        return uriVariables;
    }
}
