SwaggerUIBundle({
  dom_id: "#swagger-ui",
  url: "/v3/api-docs",
  deepLinking: true,
  filter: true,
  defaultModelsExpandDepth: 0,
  supportedSubmitMethods: ["get", "post", "put", "patch", "delete"],
  tryItOutEnabled: false,
  // 인증 정보는 새로고침 후 유지하지 않고 외부 명세 검증기도 사용하지 않는다.
  persistAuthorization: false,
  validatorUrl: null,
  queryConfigEnabled: false
});
