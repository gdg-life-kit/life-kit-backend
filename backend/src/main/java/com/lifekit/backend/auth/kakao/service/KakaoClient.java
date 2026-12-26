package com.lifekit.backend.auth.kakao.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.lifekit.backend.auth.service.AuthException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class KakaoClient {

    private static final String AUTHORIZE_URL =
            "https://kauth.kakao.com/oauth/authorize";

    private static final String TOKEN_URL =
            "https://kauth.kakao.com/oauth/token";

    private static final String TOKEN_INFO_URL =
            "https://kapi.kakao.com/v1/user/access_token_info";

    private final RestClient restClient;
    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;
    private final String appId;

    public KakaoClient(
            @Value("${LIFE_KIT_KAKAO_CLIENT_ID:}") String clientId,
            @Value("${LIFE_KIT_KAKAO_CLIENT_SECRET:}") String clientSecret,
            @Value("${LIFE_KIT_KAKAO_REDIRECT_URI:}") String redirectUri,
            @Value("${LIFE_KIT_KAKAO_APP_ID:}") String appId) {

        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.redirectUri = redirectUri;
        this.appId = appId;

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        JdkClientHttpRequestFactory factory =
                new JdkClientHttpRequestFactory(httpClient);

        factory.setReadTimeout(Duration.ofSeconds(8));

        this.restClient = RestClient.builder()
                .requestFactory(factory)
                .build();
    }

    public String authorizationUrl(String state) {
        validateConfiguration();

        return UriComponentsBuilder.fromUriString(AUTHORIZE_URL)
                .queryParam("client_id", "{clientId}")
                .queryParam("redirect_uri", "{redirectUri}")
                .queryParam("response_type", "code")
                .queryParam("state", "{state}")
                .encode()
                .buildAndExpand(Map.of(
                        "clientId", clientId,
                        "redirectUri", redirectUri,
                        "state", state))
                .toUriString();
    }

    public Long exchangeUserId(String code) {
        long expectedAppId = validateConfiguration();

        String accessToken = requestAccessToken(code);

        try {
            KakaoTokenInfo info = restClient.get()
                    .uri(TOKEN_INFO_URL)
                    .headers(headers -> headers.setBearerAuth(accessToken))
                    .retrieve()
                    .body(KakaoTokenInfo.class);

            if (info == null
                    || info.id() == null
                    || info.id() <= 0
                    || info.appId() == null
                    || info.appId() != expectedAppId
                    || info.expiresIn() == null
                    || info.expiresIn() <= 0) {

                throw unavailable();
            }

            return info.id();

        } catch (RestClientException e) {
            throw unavailable();
        }
    }

    private String requestAccessToken(String code) {
        MultiValueMap<String, String> form =
                new LinkedMultiValueMap<>();

        form.add("grant_type", "authorization_code");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("redirect_uri", redirectUri);
        form.add("code", code);

        try {
            KakaoTokenResponse response = restClient.post()
                    .uri(TOKEN_URL)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(KakaoTokenResponse.class);

            if (response == null
                    || response.accessToken() == null
                    || response.accessToken().isBlank()) {

                throw unavailable();
            }

            return response.accessToken();

        } catch (RestClientResponseException e) {
            if (isInvalidCode(e)) {
                throw new AuthException(
                        401,
                        "KAKAO_CODE_INVALID",
                        "카카오 인가 코드가 유효하지 않습니다.");
            }

            throw unavailable();

        } catch (RestClientException e) {
            throw unavailable();
        }
    }

    private boolean isInvalidCode(RestClientResponseException exception) {
        try {
            KakaoError error =
                    exception.getResponseBodyAs(KakaoError.class);

            return error != null
                    && "KOE320".equals(error.errorCode());

        } catch (RuntimeException e) {
            return false;
        }
    }

    private long validateConfiguration() {
        if (clientId.isBlank()
                || clientSecret.isBlank()
                || redirectUri.isBlank()
                || appId.isBlank()) {

            throw configurationError();
        }

        try {
            URI uri = URI.create(redirectUri);

            boolean local = "localhost".equalsIgnoreCase(uri.getHost())
                    || "127.0.0.1".equals(uri.getHost());

            boolean validScheme = "https".equalsIgnoreCase(uri.getScheme())
                    || (local && "http".equalsIgnoreCase(uri.getScheme()));

            long parsedAppId = Long.parseLong(appId);

            if (!validScheme
                    || uri.getHost() == null
                    || uri.getFragment() != null
                    || uri.getUserInfo() != null
                    || parsedAppId <= 0) {

                throw configurationError();
            }

            return parsedAppId;

        } catch (IllegalArgumentException e) {
            throw configurationError();
        }
    }

    private AuthException configurationError() {
        return new AuthException(
                500,
                "INTERNAL_ERROR",
                "카카오 인증 설정을 확인해 주세요.");
    }

    private AuthException unavailable() {
        return new AuthException(
                502,
                "KAKAO_UNAVAILABLE",
                "카카오 인증 서버에 연결할 수 없습니다.");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record KakaoTokenResponse(
            @JsonProperty("access_token") String accessToken) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record KakaoTokenInfo(
            Long id,
            @JsonProperty("app_id") Long appId,
            @JsonProperty("expires_in") Integer expiresIn) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record KakaoError(
            @JsonProperty("error_code") String errorCode) {}
}
