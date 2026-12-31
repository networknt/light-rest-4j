# openapi-mcp

The openapi-mcp handler exposes the endpoints of an OpenAPI specification as [MCP](https://modelcontextprotocol.io) tools. It lets an MCP client, such as an AI agent, call an existing REST API through a light-4j server, without changes to the API.

The handler serves an MCP endpoint (e.g. `POST /mcp`):
- `tools/list` returns the configured endpoints as tools. Each tool's name is the endpoint's `operationId`, and its input schema is built from the endpoint's parameters and request body. It is answered from the spec; the backend is not called.
- `tools/call` is translated into a REST call to the backend API, and the REST response is returned as the MCP tool result.

The handler only translates between MCP and REST. Authentication, token exchange and `Origin` checks are left to the rest of the handler chain and to the backend. Tool arguments are validated against the tool's input schema before the backend is called. The module's [McpSecurityHandler](#security-by-json-rpc-method) authenticates by JSON-RPC method and holds each tool call to its endpoint's scopes.

## Usage
### Dependency
```xml
<dependency>
    <groupId>com.networknt</groupId>
    <artifactId>openapi-mcp</artifactId>
    <version>${version.light-rest-4j}</version>
</dependency>
```

### Specification
The handler reads the same `openapi.yaml` (or `openapi.yml` / `openapi.json`) as the OpenApiHandler. It must describe the backend API, and be a single, resolved OpenAPI 3.0 spec (every `$ref` points into the spec itself). Every schema `$ref` must be to a component schema, `#/components/schemas/<name>`. The path of the first `servers` URL (the base path) must not contain a server variable such as `{version}`; put a variable path prefix in `downstreamHost` instead.

### Configuration
`openapi-mcp.yaml` has three settings, usually set in `values.yml`:

| Setting | Default | Description |
| --- | --- | --- |
| `downstreamHost` | (required) | Base URL of the backend API, an absolute `http` or `https` URL without a query, fragment or user info, e.g. `https://pets.example.com`. It may include a path prefix. |
| `endpoints` | (required) | Endpoints exposed as tools, as `{path}@{method}`. The path includes the base path of the spec's first `servers` URL. Tools are listed in this order. |
| `maxResponseBodySize` | `1048576` (1 MiB) | Maximum size of a backend response body, in bytes, from 1 to 2147483646. A larger body is replaced by an error message. |

TLS and the backend timeouts come from `client.yml` (`tls`, `request.connectTimeout` and `request.timeout`). `request.timeout` covers the whole backend call, including reading the response body.

The handler reads the request body without blocking, and a `tools/call` does not hold a worker thread while the backend answers: the reply is sent on the request's I/O thread when the backend call completes. So the number of tool calls waiting on the backend is not limited by `server.workerThreads`, and a slow backend no longer delays other requests; limit the rate of calls with `limit` if the backend needs it.

```yaml
# values.yml
openapi-mcp.downstreamHost: https://pets.example.com
openapi-mcp.endpoints:
  - /v1/pets@get
  - /v1/pets@post
  - /v1/pets/{petId}@get
```

### Handler chain
Register the handler in `handler.yml` as the last handler of the MCP endpoint's chain. Route `POST` to it, and also `GET` and `DELETE`, which it answers with `405 Method Not Allowed`, as the MCP spec recommends for servers without a `GET` stream or sessions (older MCP clients may send them):

```yaml
handler.handlers:
  - com.networknt.exception.ExceptionHandler@exception
  - com.networknt.correlation.CorrelationHandler@correlation
  - com.networknt.cors.CorsHttpHandler@cors
  - com.networknt.openapi.JwtVerifyHandler@security
  - com.networknt.audit.AuditHandler@audit
  - com.networknt.openapi.OpenApiMcpHandler@openapiMcp

handler.chains:
  mcp:
    - exception
    - correlation
    - cors
    - security
    - audit
    - openapiMcp

handler.paths:
  - path: '/mcp'
    method: 'POST'
    exec:
      - mcp
  - path: '/mcp'
    method: 'GET'
    exec:
      - mcp
  - path: '/mcp'
    method: 'DELETE'
    exec:
      - mcp
```

- `/mcp` is not in the spec, so do not put OpenApiHandler or ValidatorHandler in the chain. If AccessControlHandler runs on this chain, it denies unresolved endpoints even with `defaultDeny: false`. Only if MCP has separate authorization, add `/mcp` to `access-control.skipPathPrefixes` to bypass access control for this path and its descendants. With JwtVerifyHandler, set `skipVerifyScopeWithoutSpec: true` (or `enableVerifyScope: false`) in `security.yml`.
- Do not put BodyHandler in the chain. The handler reads the request body itself, without blocking: from the request, or, with `requestInterceptor` (RequestInterceptorInjectionHandler) ahead of it, from the copy that handler buffered and put back in the request. A body over `server.maxEntitySize` is refused with `413`. Prefer `requestInterceptor`: it refuses a body over `request-injection.maxBodyBytes` with `413` before any other handler runs. It buffers only when a request interceptor that needs the body, such as RequestBodyInterceptor, is in `service.yml`, and `/mcp` is under `request-injection.appliedBodyInjectionPathPrefixes`.
- The CORS handler rejects requests with an invalid `Origin`, as MCP requires.
- The headers of the MCP request are forwarded to the backend the way ProxyHandler forwards them, including `Authorization`, so the backend receives the token that reaches openapi-mcp. If the backend needs a different token than the MCP client sends (e.g. one from another issuer or for another audience), put a handler that replaces it, such as TokenExchangeHandler, earlier in the chain.
- For each `tools/call`, the handler adds the tool name (`toolName`) and its endpoint (`endpoint`, e.g. `/v1/pets/{petId}@get`, as for a REST call) to the request's audit info, so AuditHandler records which tool was called. Add `toolName` to the `audit` list in `audit.yml`:

  ```yaml
  # values.yml
  audit.audit: ["client_id", "user_id", "scope_client_id", "endpoint", "serviceId", "toolName"]
  # AuditHandler records only error statuses unless this is false.
  audit.auditOnError: false
  ```

  Keep `audit.statusCode` or `audit.responseTime` on (both are by default): with both off, AuditHandler writes its record before openapi-mcp runs, so the record has no tool name. AuditHandler's `statusCode` is the status of the MCP response, which is 200 even when the backend call failed.

### Security by JSON-RPC method
`McpSecurityHandler` replaces the security handler in the MCP chain. It authenticates by JSON-RPC method rather than by path, the way light-hybrid-4j's rpc-security does, with its own configuration, `mcp-security.yaml`:

| Setting | Default | Description |
| --- | --- | --- |
| `enabled` | `true` | Whether the handler runs when it is in the chain. |
| `resourceMetadataUrl` | (empty) | URL of the server's OAuth 2.0 Protected Resource Metadata (RFC 9728), sent as `resource_metadata` in the `WWW-Authenticate` header of a `401` or `403`. |
| `methodAuths` | (one `*` rule) | Rules by JSON-RPC method, below. Empty, the default, needs a token from the key server in `client.yml` for every request. |

Each rule of `methodAuths` has:

| Field | Description |
| --- | --- |
| `methods` | The JSON-RPC methods of the rule. `*` matches every method that no other rule lists, and every request without a single JSON-RPC 2.0 message: a batch, a `GET`, a `DELETE` or a body that is not JSON-RPC. A method is in at most one rule, and a `*` rule is required. |
| `anonymous` | `true` lets the methods through without credentials, e.g. for discovery before the client has a token. Not allowed for `tools/call` or `*`, or with token fields. |
| `jwkServiceIds` | The key servers in `client.yml` (`tokenKeyServiceIdAuthServers`) that may have signed the token. Required when `client.yml` has `multipleAuthServers: true`. |
| `audiences` | The token's `aud` must contain one of these. |
| `issuers` | The token's `iss` must be one of these. |
| `verifyScopes` | Default `true`. A `tools/call` token must have one of the scopes the tool's endpoint requires in the spec, found as JwtVerifyHandler finds them on the REST path, in its `scope` or `scp` claim. As there, the scopes come only from the operation's own `security`, and any one of them is enough: a spec that sets only a global `security` has no scope check on its tools. |

Startup rejects unknown settings in `mcp-security.yaml` and unknown fields in each rule. Omit `audiences` or `issuers` to skip that check. When present, each must list at least one value and every entry must be nonblank. With `multipleAuthServers: true`, startup checks every configured `jwkServiceIds` entry against `tokenKeyServiceIdAuthServers`.

Different methods can take tokens from different key servers, or the same tokens with different audiences. The token is a bearer JWT, verified by light-4j's JwtVerifier (signature and expiry, with `security.yml` and `client.yml`); each rule has its own JWT cache entries, so a token accepted for one rule is never taken from the cache for another. The refusals use light-4j's codes, with the statuses of the MCP authorization spec: `401` `ERR10002` without a bearer token, `401` `ERR10000` for an invalid token, a wrong audience or issuer, or a key that none of the rule's key servers has (light-4j's JWT handlers answer `400` `ERR10090` for that, which a client would not re-authenticate on), `401` `ERR10001` when expired, and `403` `ERR10005` for a missing scope (the tool and its endpoint are added to the audit info). Each `401` and `403` has a `WWW-Authenticate: Bearer` challenge, with `error="invalid_token"` for a token that was refused, and `error="insufficient_scope"` and the scopes that would be enough for a missing scope.

If a key server is unavailable and no usable cached key exists, light-4j reports the same verification failure as an unknown key. Clients receive `401 invalid_token` in both cases. Check the server logs for JWK refresh failures when valid tokens start failing.

The handler captures the caller as light-4j's JWT handlers do on the REST path. It adds `client_id` (or Okta's `cid`), `user_id` (or `uid`), `issuer_claims`, `email` (from `eml`), `host`, `role`, `caller_id` (the `caller_id` header) and the claims to the audit info, for AuditHandler. It clears all headers mapped by `security.passThroughClaims` before copying available claims into those headers. If several claims share a header, a missing claim leaves the value from a present claim intact. A second token in `X-Scope-Token` is not supported on `/mcp`, so `scope_client_id` stays empty. Refusals are logged with their reason, and LightHttpHandler logs each error status.

```yaml
# values.yml
mcp-security.methodAuths:
  - methods: [initialize, notifications/initialized, server/discover]
    anonymous: true
  - methods: [tools/list]
    jwkServiceIds: [keycloak]
    audiences: [petstore-mcp-discovery]
  - methods: [tools/call, '*']
    jwkServiceIds: [keycloak]
    audiences: [petstore-mcp]

# requestInterceptor buffers the /mcp body for McpSecurityHandler, without holding a thread; 413 over 256 KiB.
service.singletons:
  - com.networknt.handler.RequestInterceptor:
    - com.networknt.body.RequestBodyInterceptor
request-injection.appliedBodyInjectionPathPrefixes: [/mcp]
request-injection.maxBodyBytes: 262144

client.multipleAuthServers: true
client.tokenKeyServiceIdAuthServers:
  keycloak:
    server_url: https://keycloak.example.com
    uri: /realms/mcp/protocol/openid-connect/certs

handler.handlers:
  # ...
  - com.networknt.audit.AuditHandler@audit
  - com.networknt.handler.RequestInterceptorInjectionHandler@requestInterceptor
  - com.networknt.openapi.McpSecurityHandler@mcpSecurity
  - com.networknt.openapi.OpenApiMcpHandler@openapiMcp

handler.chains:
  mcp:
    - exception
    - correlation
    - cors
    - audit
    - requestInterceptor
    - mcpSecurity
    - openapiMcp
```

- Put the handler after `audit`, so that refused requests are audited, and after `requestInterceptor`: the handler reads the JSON-RPC method from the body that `requestInterceptor` buffered, before the token is checked, without consuming it, as light-4j's HmacHandler reads it. A `POST` whose body was not buffered is refused, because reading it here would hold a worker thread while an unauthenticated client sends it: with `417 Expectation Failed` if it has `Expect: 100-continue`, which `requestInterceptor` does not buffer (curl then sends it again without the header), and otherwise with `500` `ERR10057`, as the chain is misconfigured.
- So the body is read without holding a thread, and set `request-injection.maxBodyBytes`: without it, a body over `maxBuffers` buffers (16 MiB by default) is truncated rather than refused. RequestBodyInterceptor also parses the body into the exchange; it is audited only if `requestBody` is in `audit.audit`. Keep `limit` ahead of the handler, and set connection limits and idle timeouts at the gateway, as for any unauthenticated traffic.
- JwtVerifier checks a key server's `audience` from `client.yml` before this handler checks `audiences`, and it shares those audiences with the REST path. While no key server in `client.yml` has an `audience`, the MCP audiences can be set in `mcp-security.yaml` alone. Once any key server there has one (e.g. Okta for the REST endpoints), a token checked against a key server without one is refused, so give each MCP key server entry its own `audience` too: one entry per audience, which may share the same key URL. `client.yml` audiences are only checked with `security.bootstrapFromKeyService: true`.
- A certificate in `security.yml` (`certificate`) is matched by the token's `kid` before any key server, so a certificate key is accepted by every rule: `jwkServiceIds` limits only the keys from key servers. Keep MCP signing keys out of `security.certificate`.
- After a `security.yml` reload, the next authenticated request rebuilds the verifier. Each request uses the same configuration for certificates, clock skew, expiry and claim forwarding.

## Limitations
- **MCP versions:** `2026-07-28`, and the earlier `2025-11-25`, `2025-06-18` and `2025-03-26` (with the `initialize` handshake), over the Streamable HTTP transport. The handler is stateless in every version: it issues no session ID, offers no `GET` stream, and never responds with SSE. JSON-RPC batches and `2024-11-05` (HTTP+SSE) are not supported.
- **MCP methods:** `server/discover` (`2026-07-28`) or `initialize` and `ping` (earlier versions), plus `tools/list` and `tools/call`. Resources, prompts, subscriptions, tasks, pagination, `outputSchema` and `structuredContent` are not supported.
- **Request bodies:** only `application/json`. The tool argument `body` is forwarded as JSON.
- **Parameters:** path, query and header parameters, serialized only the OpenAPI default way: a parameter with a different `style` or `explode`, or with `content` instead of a schema, fails startup. Cookie parameters are not supported, and a parameter may not be named `body`. Header parameters named `Accept`, `Content-Type` or `Authorization` are ignored, as OpenAPI requires, so a tool call cannot replace the forwarded token. So are the hop-by-hop headers `Transfer-Encoding`, `TE`, `Keep-Alive`, `Trailer` and `Proxy-Connection`, which describe the connection to the backend. Header parameters for headers that the handler sets itself (`Accept-Encoding`, `X-Forwarded-*`) or that the HTTP client cannot send (`Host`, `Connection`, `Content-Length`, `Expect`, `Upgrade`) fail startup. An empty path argument, or one with a `.` or `..` piece between `/` or `\` characters (e.g. `..`, `../admin` or `a/../b`), or one with a piece whose part before the first `;` is `.` or `..` (e.g. `..;/admin`), is refused with `isError: true`, so that it cannot reach a path outside the endpoint. A number argument is written out in full (e.g. `1e3` becomes `1000`), so one with more than 1000 digits written out (e.g. `1e999999999`) is refused with `isError: true` too.
- **Input schemas:** parameter and request body schemas are copied as written, with referenced component schemas copied into `$defs`. OpenAPI 3.0-specific keywords (e.g. `nullable`, or a boolean `exclusiveMinimum`) are not converted to JSON Schema 2020-12, the default dialect of MCP tool schemas. openapi-parser drops the keys next to a `$ref`, so a schema with a `$ref` keeps only the `$ref`. Two changes adapt the schemas to a request: `readOnly` properties (including through a `$ref` or the property's `allOf`) are removed from `required`, as OpenAPI requires them only in responses (only from a `required` list next to the property's `properties` entry: a `required` list in one `allOf` branch that names a `readOnly` property from another branch is left as it is), and a `oneOf` or `anyOf` with a `discriminator` becomes a `oneOf` whose branches each require the discriminator property to have that branch's values (its `mapping` keys or, if it has none, its schema name unless that is another branch's `mapping` key; a branch left without values is dropped), in the property's declared type (found through `$ref` and `allOf`), so that the discriminator selects the branch even when the subschemas overlap. Each branch also requires an object.
- **Response bodies:**

  | Backend Content-Type | Tool result content |
  | --- | --- |
  | `text/*`, `application/json`, `application/xml`, `*+json`, `*+xml` | `text`, decoded as UTF-8 |
  | `image/*` | base64 `image` |
  | `audio/*` | base64 `audio` |
  | Anything else, or none (including other binary types and multipart) | Not supported: an error message, with `isError: true` |

- **Errors:** a non-2xx backend status, a body over `maxResponseBodySize`, and connection or timeout failures are returned as a tool result with `isError: true`. Redirects are not followed.
- **Validation:** tool arguments are validated against the tool's `inputSchema`, compiled once at startup with the OpenAPI 3.0 schema dialect, so `nullable` and a boolean `exclusiveMinimum`/`exclusiveMaximum` apply. `minimum` and `maximum` compare numbers of any size exactly. `format` is not checked, as on the REST path. A `discriminator` that is not next to a `oneOf` or `anyOf` of component schemas (e.g. on a base schema) is not checked either. Top-level optional arguments (parameters and `body`) that are `null` are dropped before validation, as some clients (e.g. OpenAI's strict function calling) send `null` for every optional argument they leave out; a required argument that is `null` is invalid unless its schema is `nullable`, and a required `nullable` body sent as `null` is sent to the backend as the JSON `null`. A `null` inside `body` is validated as sent, so it is invalid unless its schema is `nullable`. Invalid arguments are returned as a tool result with `isError: true` listing each error by JSON path (e.g. `Invalid arguments: $.body: required property 'name' not found`), and the backend is not called. Response bodies are not validated.
- **Startup:** the server fails to start if `mcp-security.yaml` is invalid (with McpSecurityHandler), if `downstreamHost` or `maxResponseBodySize` is invalid, if the spec's base path has a server variable, or if a configured endpoint is not in the spec, has no `operationId` or one that is not a valid MCP tool name (1 to 128 characters of `A-Z`, `a-z`, `0-9`, `_`, `-` and `.`), shares its `operationId` with another, or cannot be exposed (non-JSON request body, cookie parameter, a parameter named `body`, two parameters with the same name, a header parameter the handler cannot send, a non-default parameter serialization, a `{name}` in the path with no path parameter, a schema `$ref` that is not to a component schema, a `discriminator` property that is not a string, integer, number or boolean, a discriminator value that is not of its type or that equals another subschema's (e.g. `1` and `1.0`), a schema that refers to itself through `$ref`, `allOf`, `anyOf`, `oneOf` or `not` without a property or array item in between, or an input schema that cannot be compiled).
- **Other:** a single spec and a fixed `downstreamHost` (no service discovery). Every caller sees every tool. Restart after changes to the MCP configuration or OpenAPI specification.
