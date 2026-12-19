package com.getjobs.application.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;

/** 只查模型目录，不发送提示词或岗位。凭据、响应正文、地址和底层异常都不进入返回值。 */
final class ModelCatalogCheck {
    private static final int MAX_BYTES = 1_048_576;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private ModelCatalogCheck() {}

    static final class Failure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final String code;

        Failure(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    static void verify(URI endpoint, String credential, String model, boolean typeSafe) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) endpoint.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(5_000);
            connection.setReadTimeout(10_000);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Authorization", "Bearer " + credential);
            connection.setRequestProperty("Accept", "application/json");
            int status = connection.getResponseCode();
            if (status != 200) throw httpFailure(status);
            try (var input = connection.getInputStream()) {
                byte[] body = input.readNBytes(MAX_BYTES + 1);
                if (body.length == 0 || body.length > MAX_BYTES) throw invalidResponse();
                JsonNode root = JSON.readTree(body);
                if (root == null || !root.isObject() || root.hasNonNull("error")) throw invalidResponse();
                JsonNode items = root.path(typeSafe ? "models" : "data");
                if (!items.isArray()) throw invalidResponse();
                boolean listed = false;
                for (JsonNode item : items) {
                    JsonNode name = item.path(typeSafe ? "name" : "id");
                    if (!name.isTextual() || name.asText().isBlank()) throw invalidResponse();
                    if (model.equals(name.asText())) listed = true;
                }
                if (listed) return;
                throw new Failure("MODEL_NOT_LISTED", "已取得模型列表，但找不到所选模型。请核对模型名称和账号权限。");
            }
        } catch (SocketTimeoutException e) {
            throw new Failure("TIMEOUT", "查询模型列表超时，请检查网络后重试。");
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw invalidResponse();
        } catch (IOException | IllegalArgumentException e) {
            throw new Failure("NETWORK", "无法连接服务商，请检查网络、证书和接口地址。");
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static Failure invalidResponse() {
        return new Failure("BAD_RESPONSE", "未收到有效的模型列表，请核对接口地址和兼容性。");
    }

    private static Failure httpFailure(int status) {
        String hint = switch (status) {
            case 401 -> "密钥鉴权失败，请核对服务商和 API Key，勿添加 Bearer 前缀。";
            case 402 -> "请检查账户余额或计费状态。";
            case 403 -> "访问被拒绝，请检查密钥权限。";
            case 404, 405 -> "模型列表接口不可用，请核对地址或服务商是否支持此接口。";
            case 429 -> "请求受限，请稍后再试。";
            default -> status >= 300 && status < 400 ? "已阻止重定向，请填写最终接口地址。" : "未取得模型列表，请稍后重试。";
        };
        return new Failure("UPSTREAM_" + status, "服务商返回 " + status + "：" + hint);
    }
}
