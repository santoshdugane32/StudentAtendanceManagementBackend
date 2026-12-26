package com.example.attendance.config;

import com.example.attendance.service.FaceRecognitionClient;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Fails fast during startup when required production settings are missing,
 * blank, unexpanded, or insecure. Never includes configuration values, URLs,
 * credentials, query parameters, or secrets in error messages.
 *
 * <p>For PostgreSQL TLS ({@code DB_URL} / {@code spring.datasource.url}),
 * {@code sslmode=verify-full} with the appropriate trusted CA certificate
 * ({@code sslrootcert}) is the preferred production configuration because it
 * verifies the server's identity in addition to encrypting the connection.
 * {@code require} encrypts the connection but does not verify server identity.
 */
@Component
@Profile("prod")
public class ProductionConfigValidator implements InitializingBean {

    private static final Set<String> ALLOWED_DB_SSLMODES = Set.of(
            "require",
            "verify-ca",
            "verify-full"
    );
    private static final Pattern IPV4_LITERAL = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Pattern IPV6_LITERAL = Pattern.compile("^[0-9a-f:.]+$");

    private final Environment environment;

    public ProductionConfigValidator(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        List<String> invalidSettings = new ArrayList<>();

        String dbUrl = readPropertySafely("spring.datasource.url");
        if (isMissingOrUnresolved(dbUrl)) {
            invalidSettings.add("DB_URL (spring.datasource.url)");
        } else if (!isValidProductionPostgresUrl(dbUrl.trim())) {
            invalidSettings.add(
                    "DB_URL (must be a valid jdbc:postgresql:// URL with explicit sslmode of require, verify-ca, or verify-full; verify-full with trusted CA certificate is preferred)"
            );
        }

        String frontendUrl = readPropertySafely("app.frontend-url");
        if (isMissingOrUnresolved(frontendUrl)) {
            invalidSettings.add("FRONTEND_URL (app.frontend-url)");
        } else if (!isValidProductionHttpsUrl(frontendUrl.trim(), false)) {
            invalidSettings.add(
                    "FRONTEND_URL (must be a valid absolute non-local HTTPS URL)"
            );
        }

        String corsOrigins = readPropertySafely("app.cors.allowed-origins");
        if (isMissingOrUnresolved(corsOrigins)) {
            invalidSettings.add("CORS_ALLOWED_ORIGINS (app.cors.allowed-origins)");
        } else if (!isValidProductionCorsOrigins(corsOrigins)) {
            invalidSettings.add(
                    "CORS_ALLOWED_ORIGINS (must contain only valid non-local HTTPS origins without wildcards or blank entries)"
            );
        }

        String faceApiKey = readPropertySafely("face.recognition.api-key");
        if (isMissingOrUnresolved(faceApiKey)) {
            invalidSettings.add("FACE_SERVICE_API_KEY (face.recognition.api-key)");
        } else if (!FaceRecognitionClient.isStrongServiceKey(faceApiKey)) {
            invalidSettings.add(
                    "FACE_SERVICE_API_KEY (must be at least "
                            + FaceRecognitionClient.MIN_SERVICE_KEY_LENGTH
                            + " characters)"
            );
        }

        if (!invalidSettings.isEmpty()) {
            throw new IllegalStateException(
                    "Missing or invalid required production configuration: "
                            + String.join(", ", invalidSettings)
            );
        }
    }

    private boolean isValidProductionCorsOrigins(String rawOrigins) {
        String[] parts = rawOrigins.split(",", -1);
        if (parts.length == 0) {
            return false;
        }
        for (String part : parts) {
            String origin = part.trim();
            if (origin.isEmpty() || !isValidProductionHttpsUrl(origin, true)) {
                return false;
            }
        }
        return true;
    }

    private boolean isValidProductionHttpsUrl(String value, boolean requireStrictOrigin) {
        if (value == null || value.isEmpty() || value.contains("*")) {
            return false;
        }

        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException ex) {
            return false;
        }

        if (!uri.isAbsolute() || uri.isOpaque()) {
            return false;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        if (uri.getRawUserInfo() != null) {
            return false;
        }
        String host = uri.getHost();
        if (host == null || host.isBlank() || isLocalOrLoopbackHost(host)) {
            return false;
        }
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) {
            return false;
        }
        if (uri.getRawFragment() != null) {
            return false;
        }
        if (requireStrictOrigin) {
            if (uri.getRawQuery() != null) {
                return false;
            }
            String path = uri.getRawPath();
            if (path != null && !path.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private boolean isLocalOrLoopbackHost(String rawHost) {
        String host = rawHost.trim().toLowerCase(Locale.ROOT);
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (host.isEmpty()
                || host.equals("localhost")
                || host.endsWith(".localhost")
                || host.equals("localhost.localdomain")) {
            return true;
        }

        if (IPV4_LITERAL.matcher(host).matches()) {
            String[] octets = host.split("\\.");
            int[] values = new int[4];
            for (int i = 0; i < 4; i++) {
                try {
                    values[i] = Integer.parseInt(octets[i]);
                } catch (NumberFormatException ex) {
                    return false;
                }
                if (values[i] < 0 || values[i] > 255) {
                    return false;
                }
            }
            return values[0] == 127
                    || (values[0] == 0 && values[1] == 0 && values[2] == 0 && values[3] == 0);
        }

        // Only parse numeric IPv6 literals via InetAddress to avoid any DNS lookup.
        if (host.contains(":") && IPV6_LITERAL.matcher(host).matches()) {
            try {
                InetAddress addr = InetAddress.getByName(host);
                return addr.isLoopbackAddress() || addr.isAnyLocalAddress();
            } catch (UnknownHostException ex) {
                return true;
            }
        }

        return false;
    }

    private boolean isValidProductionPostgresUrl(String dbUrl) {
        if (dbUrl.length() <= "jdbc:".length()
                || !dbUrl.regionMatches(true, 0, "jdbc:postgresql://", 0, "jdbc:postgresql://".length())) {
            return false;
        }

        int fragmentIndex = dbUrl.indexOf('#');
        if (fragmentIndex >= 0) {
            return false;
        }

        int queryIndex = dbUrl.indexOf('?');
        if (queryIndex < 0) {
            return false;
        }

        String baseUrl = dbUrl.substring("jdbc:".length(), queryIndex);
        String query = dbUrl.substring(queryIndex + 1);
        if (query.isBlank()) {
            return false;
        }

        if (!isValidPostgresBaseUri(baseUrl)) {
            return false;
        }

        List<String> sslModes = extractQueryParameterValues(query, "sslmode");
        if (sslModes == null || sslModes.size() != 1) {
            return false;
        }

        String sslMode = sslModes.get(0).trim().toLowerCase(Locale.ROOT);
        return ALLOWED_DB_SSLMODES.contains(sslMode);
    }

    private boolean isValidPostgresBaseUri(String baseUrl) {
        URI uri;
        try {
            uri = new URI(baseUrl);
        } catch (URISyntaxException ex) {
            return false;
        }
        if (!uri.isAbsolute() || !"postgresql".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            return false;
        }
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) {
            return false;
        }
        String path = uri.getPath();
        return path != null && path.length() > 1 && path.startsWith("/");
    }

    private List<String> extractQueryParameterValues(String query, String targetKey) {
        List<String> values = new ArrayList<>();
        String[] pairs = query.split("&", -1);
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                return null;
            }
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                return null;
            }
            String rawKey = pair.substring(0, eq);
            String rawValue = pair.substring(eq + 1);
            String decodedKey;
            String decodedValue;
            try {
                decodedKey = URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
                decodedValue = URLDecoder.decode(rawValue, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ex) {
                return null;
            }
            if (decodedKey.equalsIgnoreCase(targetKey)) {
                values.add(decodedValue);
            }
        }
        return values;
    }

    private String readPropertySafely(String key) {
        try {
            return environment.getProperty(key);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private boolean isMissingOrUnresolved(String value) {
        if (value == null) {
            return true;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() || (trimmed.startsWith("${") && trimmed.endsWith("}"));
    }
}
