# Change Log

## Unreleased

- With body handling and validation enabled, empty requests to operations with `requestBody.required: true` now return HTTP 400 (`ERR11014`), including requests with a non-JSON or missing Content-Type. See [#144](https://github.com/networknt/light-rest-4j/issues/144).

- MCP tool input schemas now list a header once when its operation and path declarations differ only in case. Use the operation's spelling, schema and required flag. See [#479](https://github.com/networknt/light-rest-4j/issues/479).

- Access control now returns HTTP 403 before evaluating rules when path values conflict with a route identifier. Use distinct names for route identifiers and matrix parameters. See [#504](https://github.com/networknt/light-rest-4j/issues/504).

- **Before upgrading**, check form query parameters that omit `explode` and form query objects that explicitly set `explode: true`. Form queries now default to `explode: true`, including inherited parameters and queries with no explicit style. Send arrays as `?ids=1&ids=2`. A comma stays inside one item, so `?ids=1,2` fails integer-array validation. Set `explode: false` to keep comma-separated arrays.
  For objects, declare `type: object` on the parameter schema itself, even when using `allOf`. Exploded objects include only properties declared directly on that schema. Send a declared property as `?mode=light`. The parameter name alone (such as `?filter=anything`) no longer counts as supplying the object.
  If no declared property is supplied, a required object returns HTTP 400 and an optional object is absent (`null`). This always happens for exploded free-form objects with no declared properties and for objects whose properties appear only in `allOf`. Declare known properties directly. If keys are unknown in advance, set `explode: false` and send comma-separated keys and values such as `?filter=mode,light`.

- Added [McpSecurityHandler](openapi-mcp/README.md) to authenticate MCP requests by JSON-RPC method and verify tool scopes. Place it after `requestInterceptor` and before `openapiMcp`. Configure method rules in `mcp-security.yaml`.

- **Before upgrading**, review access rules that read `pathParameters`. OpenAPI parsing supplies the same values to rules on HTTP/1.1 and HTTP/2. A scalar such as `;code=a,b` gives `pathParameters.code.First` the full string `a,b`. For matrix arrays and single-item simple arrays, `First` and `Last` select parsed items. These lookups return HTTP 403 for label arrays and multi-item simple arrays.
  For parsed arrays and objects, the standard executor supports null, empty and blank checks. For arrays, use `notContains` with a plain item value. Other whole-array comparisons return 403. Item operands must be literal values without the item separator or a label's leading dot. Use named object fields such as `pathParameters.options.mode`. Object fields named `First` or `Last` must be declared in the schema. Exploded matrix objects sharing an undeclared field alias supply its values in URL order.
  Only null checks can omit `propertyPath` or target the entire `pathParameters` map when it contains a parsed array or object. Parameters without parsed values retain Undertow’s original deques. If the executor replaces the rules during evaluation, the request can receive HTTP 403 even when the new rules allow it. See [#497](https://github.com/networknt/light-rest-4j/issues/497).

- **Before upgrading**, check matrix path parameters against their declared names. Matrix scalars now preserve commas on HTTP/1.1 and HTTP/2, so `;code=a,b` supplies `a,b` on both protocols. Matrix segments must start with a semicolon. A missing or misspelled name for a matrix scalar, array or non-exploded object now returns HTTP 400 (`ERR11004`). A bare `;options` still supplies an empty object when the schema permits it. See [#484](https://github.com/networknt/light-rest-4j/issues/484).

- **Before upgrading**, send literal commas between items in non-exploded `form` query arrays and objects and between fields in comma-delimited path objects. An encoded comma (`%2C`) stays inside a key or value. For example, `?colors=red%2Cblue` now supplies one item, while `?colors=red,blue` supplies two. Validation and services both see this change, even when the request still passes validation. Space- and pipe-delimited query lists keep their existing behavior. See [#489](https://github.com/networknt/light-rest-4j/issues/489).

- Bracketed query keys such as `colors[0]` no longer interrupt parsing of later query parameters, headers or cookies. Only `deepObject` uses bracketed keys to match a parent parameter. A parsing failure is logged per parameter so the others can still be deserialized. See [#488](https://github.com/networknt/light-rest-4j/issues/488).
  **Before upgrading**, declare `style: deepObject` and `explode: true` on object query parameters whose clients send bracketed keys such as `?filter[mode]=light`. With the default `form` style, that request now leaves `filter` absent. A required `filter` returns HTTP 400 (`ERR11000`), and services reading an optional `filter` may receive `null` instead of an empty map.

- **Before upgrading**, check clients against the query and path parameters declared on each OpenAPI path item. Missing required query parameters and values that violate inherited schemas now return HTTP 400. Parsing and validation use the same declarations. An operation replaces a path-level parameter only when its location and name match. Only header names ignore case. Query and header parameters declared with `content` enforce presence only. Exploded matrix objects now read only their own path segment and decode each value once, preserving literal `+`. Omitted properties of exploded query and matrix path objects stay absent. Services reading these maps should handle missing keys instead of assuming an empty string. An encoded comma (`%2C`) in a path array item stays part of the item. Clients sending a whole list as `1%2C2%2C3` must use literal separators (`1,2,3`) to send three items. See [#478](https://github.com/networknt/light-rest-4j/issues/478).

- **Before upgrading**, check clients that call routes with multiple path parameters. Request validation now continues after a valid parameter and returns HTTP 400 (`ERR11004`) if a later value violates its schema. Previously, those requests could pass validation. Path parameter names are case-sensitive. Literal `+` characters are preserved, and array and object values can be validated from the matched OpenAPI path even without a handler template. See [#477](https://github.com/networknt/light-rest-4j/issues/477).

- **Before upgrading**, check clients that send OpenAPI cookies. Request validation now reads ordinary cookies from the `Cookie` header. A separate header with the same name no longer satisfies a required cookie. Invalid optional cookies now return HTTP 400, including malformed numbers and booleans. Path-level cookies, including arrays and objects, are parsed and validated unless the operation replaces the same case-sensitive cookie name. See [#476](https://github.com/networknt/light-rest-4j/issues/476).

- Request validation now uses the operation's header or cookie definition when it overrides a path-level parameter. Header names match regardless of case. Cookie names match exactly. Other path-level requirements still apply. See [#471](https://github.com/networknt/light-rest-4j/issues/471).

- JWT, access control and OpenAPI validation now match `skipPathPrefixes` on whole path segments. Blank entries are ignored. Access control denies unresolved endpoints with HTTP 403 (`ERR10098`) even when `defaultDeny: false`. That setting only applies to resolved endpoints without rules. `JwtVerifyHandler`, `SimpleJwtVerifyHandler`, `SwtVerifyHandler`, access control and OpenAPI validation reject dot segments with HTTP 400 (`ERR10099`) before checking skip rules. **Before upgrading**, register protected routes in the spec and explicitly skip only paths intended to bypass access control. Remove literal and encoded dot segments from client and proxy paths. Add `ERR10098` and `ERR10099` if you override `status.yml`. Add explicit entries for sibling paths that should still be skipped. For example, `/health` covers `/health/live` but excludes `/health-admin`. Requires the light-4j matcher from [#2973](https://github.com/networknt/light-4j/issues/2973). See [#465](https://github.com/networknt/light-rest-4j/issues/465).

- Access rules can read parsed `requestBody` maps and lists on all supported methods, including DELETE. When a rule reads this key, a nonempty unparsed body prevents forwarding (HTTP 403). Empty requests retain normal missing-field semantics. Role-only rules and endpoints without rules do not require body parsing.
  - In a service, run BodyHandler before access control for body-dependent rules. It parses `application/json`. For vendor JSON and `application/merge-patch+json`, supply a parser that attaches a map or list.
  - On a gateway or sidecar, built-in request injection covers POST, PUT and PATCH only. For these methods include the affected paths in `request-injection.appliedBodyInjectionPathPrefixes` and run RequestBodyInterceptor before access control. BodyHandler consumes the proxy stream. The interceptor does not attach structured XML or form data. For those routes, use a forwarding-safe parser or authorize without body fields.
  - Gateway DELETE requests with nonempty bodies need a separate forwarding-safe parser before body-dependent access rules. Adding a DELETE path to the injection list alone still results in HTTP 403.
  - For gateway clients sending `Expect: 100-continue`, enable `expect-100-continue.enabled` and run Expect100ContinueHandler before RequestInterceptorInjectionHandler. Include the affected paths in both `expect-100-continue.inPlacePathPrefixes` and `request-injection.appliedBodyInjectionPathPrefixes`. A pending expectation skips injection and can trigger HTTP 403.
  - Unknown-length body checks wait up to five seconds on the request channel, including streams attached by BodyHandler. Custom streams without a bounded read contract are denied when their length is unknown and a rule needs the body. All access denials release the worker without waiting for incomplete raw uploads attached by BodyHandler.
  - Configure a server read or idle timeout for body parsing and stalled HTTP/2 connections. After a denial, Undertow drains HTTP/2 uploads asynchronously so the client can receive the error response. The five-second probe limit does not bound this drain. Connection timeouts can affect slow responses and may leave an individual stream open if other streams keep the connection active.
  - Custom executors must evaluate conditions against the supplied payload directly. Copying the map defeats detection of missing body lookups. Keep authorization actions free of side effects because the handler checks body availability after evaluation.

- With `skipVerifyScopeWithoutSpec: true`, JWT and SWT handlers now forward requests without a matching OpenAPI operation only once, after applying `passThroughClaims` headers. See [#461](https://github.com/networknt/light-rest-4j/issues/461).

- Access-control rules (`req-acc`) in `rule.endpointRules` now match the HTTP method regardless of case. Previously, `AccessControlHandler` ignored a rule with an upper-case method, such as `/v1/pets@POST`. Paths must still match in full, including case. An exact key wins, followed by the first configured key that differs only in method case. The fix is in light-4j, so it needs the light-4j version used by this release. See [light-4j #2948](https://github.com/networknt/light-4j/issues/2948).
  **Before upgrading**, review access rules whose method isn't in lower case, and keys that differ only in method case. Access decisions can change:
  - With `defaultDeny: false`, a rule that was ignored can now deny requests that were allowed.
  - With `defaultDeny: true`, a rule that was ignored can now allow requests that were denied.
- Follow up on PR #447: publish authoritative OpenAPI routing generations atomically, serve the last good generation after failed reloads with a one-second retry cooldown, and bind metadata, security, and request/response validation to each request's routing generation. Validators recover when constructed before metadata and refresh when the published spec changes.
- Canonicalize multi-spec routing prefixes once, accept legacy keys such as `v1` as `/v1`, reject duplicate routing aliases (including collisions with the reserved `/adm` mapping), and use locale-independent HTTP methods. Previously nonmatching keys such as `v1` now route `/v1/...`; review existing mappings before upgrading.
- Preserve root-level `/adm` endpoints in multi-spec mode; use the selected helper's actual base path for normalization.
- Retain `OpenApiHandler.helper` and `helperMap` as deprecated best-effort read mirrors; direct writes no longer update routing, and combined reads of these separate fields are not atomic. Use one `routingSnapshot()` read for a consistent generation. The standalone response-validator constructor warns when no registered schema owner is available; URI validation still fails closed with `ERR11018`.
- Serialize global metadata publication across handler instances, let concurrent traffic use the last good generation during reload, and reuse validator maps for live routing generations without letting old requests evict the current generation. Preserve the mapped-config `isEnabled()` contract and the public `findMatchingPrefix` utility's alias behavior. SWT fallback uses the selected spec's base path and canonical endpoint.

## [2.5.1](https://github.com/networknt/light-rest-4j/tree/2.5.1) (2026-11-21)

**Commits:**

- upgrade to version 2.5.1 before release in 2.x branch ([cc325f5](https://github.com/networknt/light-rest-4j/commit/cc325f536401ed8362af6805d24907c1d35d5539)) (by Steve Hu)
- upgrade logback to 1.6.8 from 1.6.7 ([d6696d2](https://github.com/networknt/light-rest-4j/commit/d6696d2c4084fb4fa4e3da4b90eb526675b359e5)) (by Steve Hu)
- upgrade logback to 1.6.7 from 1.6.6 ([3d2a321](https://github.com/networknt/light-rest-4j/commit/3d2a32142531988671f67b0f0704fd8b8e7b5767)) (by Steve Hu)
- upgrade maven-version to 2.25.2 from 2.23.0 ([ee88880](https://github.com/networknt/light-rest-4j/commit/ee8888064434376cf3b19a2094785767e773ce92)) (by Steve Hu)
- upgrade maven-surefire to 3.6.1 from 3.6.0 ([236d597](https://github.com/networknt/light-rest-4j/commit/236d597384129a07585c3708a63dac52ea862cfb)) (by Steve Hu)
- upgrade to version 2.5.1-SNAPSHOT after release in 2.x branch ([96d20b7](https://github.com/networknt/light-rest-4j/commit/96d20b7eb019c2f5493d87a224e473294fb37a8f)) (by Steve Hu)

## [2.5.0](https://github.com/networknt/light-rest-4j/tree/2.5.0) (2026-11-04)

**Commits:**

- upgrade to version 2.5.0 before release in 2.x branch ([c5bdae7](https://github.com/networknt/light-rest-4j/commit/c5bdae79dd1affd2da63fbc9c2e36f5d38c38775)) (by Steve Hu)
- upgrade to version 2.5.0-SNAPSHOT after release in 2.x branch ([424e0e8](https://github.com/networknt/light-rest-4j/commit/424e0e8ed38237b02f7cbb9acfe74cc51cc60995)) (by Steve Hu)
- upgrade encoder to 1.6.0 from 1.5.0 ([20d3721](https://github.com/networknt/light-rest-4j/commit/20d3721b90a6c516b91a2c02b3af48ff6fc31453)) (by Steve Hu)
- upgrade jackson to 2.22.4 from 2.22.3 ([67dbc13](https://github.com/networknt/light-rest-4j/commit/67dbc13c31e93727ab86f0bf2248c92bfc8a4bf2)) (by Steve Hu)
- upgrade logback to 1.6.6 from 1.6.5 ([d843107](https://github.com/networknt/light-rest-4j/commit/d8431071c7e039713fc01272a539946910dbd9e7)) (by Steve Hu)
- Supply explicit passwords for encrypted security test fixtures (#455) ([9d1f2ba](https://github.com/networknt/light-rest-4j/commit/9d1f2baf544815b7a53ce42be166b508d144f16a)) (by Steve Hu)
- docs: backport consuming HSTS configuration to 2.x (#453) ([c16ff27](https://github.com/networknt/light-rest-4j/commit/c16ff27f7418b498d9e6888013b0573ece78703c)) (by Steve Hu)
- Fix OpenAPI routing publication and validator reload consistency (#448) ([795f64c](https://github.com/networknt/light-rest-4j/commit/795f64cd7ec80f66ae730680377b322fe550ffb7)) (by Steve Hu)
- Fix response validation lookup in multi-spec mode (#447) ([829ffc6](https://github.com/networknt/light-rest-4j/commit/829ffc6e64a5df3f8197288228075b8bf357fc7e)) (by Steve Hu)
- Fix unintended injected OpenAPI base paths (#445) ([1836dab](https://github.com/networknt/light-rest-4j/commit/1836dab2a872d3c6978402c09ec679ed3daee248)) (by Steve Hu)
- upgrade maven-version to 2.23.0 from 2.22.0 ([522ad7f](https://github.com/networknt/light-rest-4j/commit/522ad7fd27a7fef26984c1bd9081f91e7ef4c452)) (by Steve Hu)
- upgrade to version 2.4.2-SNAPSHOT after release in master branch ([f157c9d](https://github.com/networknt/light-rest-4j/commit/f157c9dd21f6179afc5b10540cb0a949312f4d6f)) (by Steve Hu)

## [2.4.1](https://github.com/networknt/light-rest-4j/tree/2.4.1) (2026-10-11)

**Commits:**

- upgrade to version 2.4.1 before release in master branch ([c54fbcb](https://github.com/networknt/light-rest-4j/commit/c54fbcb5067e0ce5e58ce6d5b1121a47eccdc315)) (by Steve Hu)
- upgrade maven-gpg to 3.2.8 from 3.2.7 ([5db2ab7](https://github.com/networknt/light-rest-4j/commit/5db2ab792ad22b613ed7484834af89f7adc21485)) (by Steve Hu)
- build: upgrade JUnit to 6.1.3 ([21835b4](https://github.com/networknt/light-rest-4j/commit/21835b43d28d6e76b7c9c9f5e11d239f609aeaa0)) (by Steve Hu)
- upgrade udertow to 2.4.4.Final from 2.4.1.Final ([a2ccfbb](https://github.com/networknt/light-rest-4j/commit/a2ccfbbdf6a27a667a82ce0f343df3db0ebb414c)) (by Steve Hu)
- upgrade logback to 1.6.5 from 1.6.3 ([4458006](https://github.com/networknt/light-rest-4j/commit/44580065378c634aa81ee6131be79d178a083d85)) (by Steve Hu)
- upgrade json-schema-validator to 2.0.8 from 2.0.7 ([2011782](https://github.com/networknt/light-rest-4j/commit/20117827fec0363835b0c75deefea89b07bb35d0)) (by Steve Hu)
- upgrade encoder to 1.5.0 from 1.3.1 ([b3a6811](https://github.com/networknt/light-rest-4j/commit/b3a6811dc69388108183de0231d68635d2a408b9)) (by Steve Hu)
- upgrade to version 2.4.1-SNAPSHOT after release in master branch ([168d123](https://github.com/networknt/light-rest-4j/commit/168d12366c9d1b2483db6cbde8cabe7c0478283c)) (by Steve Hu)

## [2.4.0](https://github.com/networknt/light-rest-4j/tree/2.4.0) (2026-10-07)

**Commits:**

- upgrade to version 2.4.0 before release in master branch ([37d5cf5](https://github.com/networknt/light-rest-4j/commit/37d5cf5f9b6e9e47da499e8a707e943659f15ceb)) (by Steve Hu)
- upgrade maven-javadoc to 3.12.0 from 3.4.1 ([e4909fd](https://github.com/networknt/light-rest-4j/commit/e4909fdf09d03cd7e7bcff3331481e363d25500c)) (by Steve Hu)
- upgrade maven-version to 2.22.0 from 2.4 ([fc8b55f](https://github.com/networknt/light-rest-4j/commit/fc8b55f63bd2406ff8c72933774f90494636d553)) (by Steve Hu)
- upgrade mockito to 5.24.0 ([dee2aae](https://github.com/networknt/light-rest-4j/commit/dee2aaeb71a28c63d2a5eef785b2c4336fa47680)) (by Steve Hu)
- upgrade slf4j to 2.0.20 from 2.0.19 ([b05f6f5](https://github.com/networknt/light-rest-4j/commit/b05f6f51d67edcb310c051b21b504ed55aad7bdc)) (by Steve Hu)
- upgrade jose4j to 0.9.7 from 0.9.6 ([8ff2bd3](https://github.com/networknt/light-rest-4j/commit/8ff2bd3b08a0d87ec9b3a95bd1b1212ac95b367f)) (by Steve Hu)
- upgrade jackson to 2.22.3 from 2.22.1 ([a722bb9](https://github.com/networknt/light-rest-4j/commit/a722bb9c6c7196de0c5691bf53ea620de60ba568)) (by Steve Hu)
- upgrade to version 2.3.8-SNAPSHOT after release in master branch ([bb32fe7](https://github.com/networknt/light-rest-4j/commit/bb32fe7f4fe2189164b98767e17c76178037d1df)) (by Steve Hu)
- upgrade slf4j to 2.0.19 from 2.0.17 ([9983640](https://github.com/networknt/light-rest-4j/commit/99836405ad762a0aa75e2b3975ea023acbc7f35b)) (by Steve Hu)
- upgrade maven-surefire to 3.6.0 ([9dbe318](https://github.com/networknt/light-rest-4j/commit/9dbe318c6e3a27c58d0b7a6d974f429240d9976e)) (by Steve Hu)
- upgrade logback to 1.6.3 from 1.5.37 ([06b1976](https://github.com/networknt/light-rest-4j/commit/06b1976f9f641d1d0634985236fbbadecb27fa11)) (by Steve Hu)
- upgrade central-publishing-maven to 0.11.0 from 0.7.0 ([6eaf4cd](https://github.com/networknt/light-rest-4j/commit/6eaf4cdb1382609c3d67af7fd8f5107320dd80d6)) (by Steve Hu)
- fixes #443 Safely publish ValidatorConfig and SpecificationConfig cached singletons ([83a803f](https://github.com/networknt/light-rest-4j/commit/83a803fa06cd0829a535cfd5f3096ab59e8e5fe0)) (by Steve Hu)
- upgrade json-schema-validator 2.0.7 ([f4bf910](https://github.com/networknt/light-rest-4j/commit/f4bf910e1facd4ea2d6eae38c58c6e2c2f64379e)) (by Steve Hu)
- update json-schema-validator version to 2.0.7 ([502b30b](https://github.com/networknt/light-rest-4j/commit/502b30bfffa0196c4c1e6647fb07113be09fab52)) (by Steve Hu)
- fixes #442 migration changes ([53f26c7](https://github.com/networknt/light-rest-4j/commit/53f26c76c48a99fd547d7f71d8be1e4ceb1358b6)) (by Steve Hu)
- fixes #442 upgrade json-schema-validator to 2.0.5 from 1.5.1 ([d4e4a8f](https://github.com/networknt/light-rest-4j/commit/d4e4a8f3047ac1c4d91fee115d854725b75d197a)) (by Steve Hu)
- update json-schema-validator version to 2.0.5 ([c81b248](https://github.com/networknt/light-rest-4j/commit/c81b2489d1cc2eeda43499510831bb78df4e5593)) (by Steve Hu)
- upgrade to version 2.3.8-SNAPSHOT after release in master branch ([1253f1f](https://github.com/networknt/light-rest-4j/commit/1253f1f2a93344375f7ff945b030fa1f03da4e70)) (by Steve Hu)

## [2.3.8](https://github.com/networknt/light-rest-4j/tree/2.3.8) (2026-08-20)


**Behavior changes:**

- Upgrade json-schema-validator to 2.0.5. When `handleNullableField` is `false`, a null value for a schema with `nullable: true` is rejected as documented by the validator configuration.


## [2.3.7](https://github.com/networknt/light-rest-4j/tree/2.3.7) (2026-08-12)


**Merged pull requests:**


## [2.3.6](https://github.com/networknt/light-rest-4j/tree/2.3.6) (2026-08-05)


**Merged pull requests:**


## [2.3.5](https://github.com/networknt/light-rest-4j/tree/2.3.5) (2026-07-29)


**Merged pull requests:**




## [2.3.4](https://github.com/networknt/light-rest-4j/tree/2.3.4) (2026-05-05)


**Merged pull requests:**


- fixes \#430 replace RuleLoaderStartupHook with MultiThreadRuleExecutor [\#431](https://github.com/networknt/light-rest-4j/pull/431) ([stevehu](https://github.com/stevehu))


## [2.3.3](https://github.com/networknt/light-rest-4j/tree/2.3.3) (2026-02-19)


**Merged pull requests:**




## [2.3.2](https://github.com/networknt/light-rest-4j/tree/2.3.2) (2026-02-02)


**Merged pull requests:**


- Issue412 [\#422](https://github.com/networknt/light-rest-4j/pull/422) ([stevehu](https://github.com/stevehu))


## [2.3.1](https://github.com/networknt/light-rest-4j/tree/2.3.1) (2025-09-19)


**Merged pull requests:**


- [pre-commit.ci] pre-commit autoupdate [\#417](https://github.com/networknt/light-rest-4j/pull/417) ([pre-commit-ci](https://github.com/apps/pre-commit-ci))


## [2.3.0](https://github.com/networknt/light-rest-4j/tree/2.3.0) (2025-06-25)


**Merged pull requests:**




## [2.2.2](https://github.com/networknt/light-rest-4j/tree/2.2.2) (2025-06-05)


**Merged pull requests:**




## [2.2.1](https://github.com/networknt/light-rest-4j/tree/2.2.1) (2025-03-22)


**Merged pull requests:**


- Added generated json-schema and yaml annotations to REST configs. [\#412](https://github.com/networknt/light-rest-4j/pull/412) ([KalevGonvick](https://github.com/KalevGonvick))


## [2.2.0](https://github.com/networknt/light-rest-4j/tree/2.2.0) (2025-02-12)


**Merged pull requests:**


- fixes \#409 update AccessControlHandler for FGA [\#410](https://github.com/networknt/light-rest-4j/pull/410) ([stevehu](https://github.com/stevehu))
- fixes \#407 implement isSkipAuth method in the jwt handler [\#408](https://github.com/networknt/light-rest-4j/pull/408) ([stevehu](https://github.com/stevehu))


## [2.1.37](https://github.com/networknt/light-rest-4j/tree/2.1.37) (2024-09-20)


**Merged pull requests:**


## [2.1.36](https://github.com/networknt/light-rest-4j/tree/2.1.36) (2024-08-27)


**Merged pull requests:**


- fixes \#396 use the handleRequest from abstract handlers for security … [\#397](https://github.com/networknt/light-rest-4j/pull/397) ([stevehu](https://github.com/stevehu))
- fixes \#394 Add a test case for invalid token for UnifiedSecurityHandler [\#395](https://github.com/networknt/light-rest-4j/pull/395) ([stevehu](https://github.com/stevehu))
## [2.1.35](https://github.com/networknt/light-rest-4j/tree/2.1.35) (2024-08-17)


**Merged pull requests:**


- fixes \#392 remove UnifiedSecurityHandler from openapi-security as it … [\#393](https://github.com/networknt/light-rest-4j/pull/393) ([stevehu](https://github.com/stevehu))
- fixes \#390 update values.yml to change openapi-security to security [\#391](https://github.com/networknt/light-rest-4j/pull/391) ([stevehu](https://github.com/stevehu))
- fixes \#388 use security.yml for config and remove dup JwtVerifier ins… [\#389](https://github.com/networknt/light-rest-4j/pull/389) ([stevehu](https://github.com/stevehu))
- fixes \#386 move unified-config and some security classes to light-4j [\#387](https://github.com/networknt/light-rest-4j/pull/387) ([stevehu](https://github.com/stevehu))
- fixes \#384 Fix the PojoSchema to add new methods as openapi-parser is… [\#385](https://github.com/networknt/light-rest-4j/pull/385) ([stevehu](https://github.com/stevehu))
- fixes \#382 update test cases to add use sig for the jwk response [\#383](https://github.com/networknt/light-rest-4j/pull/383) ([stevehu](https://github.com/stevehu))
- fixes \#380 validator error doesnot have the name for the header, path… [\#381](https://github.com/networknt/light-rest-4j/pull/381) ([stevehu](https://github.com/stevehu))
- fixes \#378 Add another jwt verifier for tokens without scopes [\#379](https://github.com/networknt/light-rest-4j/pull/379) ([stevehu](https://github.com/stevehu))
- fixes \#358 upgrade the json-schema-validator to 1.4.3 [\#376](https://github.com/networknt/light-rest-4j/pull/376) ([stevehu](https://github.com/stevehu))
- fixes \#374 update the exception handler when loading openapi.yaml [\#375](https://github.com/networknt/light-rest-4j/pull/375) ([stevehu](https://github.com/stevehu))
## [2.1.34](https://github.com/networknt/light-rest-4j/tree/2.1.34) (2024-06-22)


**Merged pull requests:**


- fixes \#372 update openapi-inject to add cache explore endpoint [\#373](https://github.com/networknt/light-rest-4j/pull/373) ([stevehu](https://github.com/stevehu))
- fixes \#370 Update JwtVerifyHandler and SwtVerifyHandler [\#371](https://github.com/networknt/light-rest-4j/pull/371) ([stevehu](https://github.com/stevehu))
- fixes \#368 Add a test case and configurations to test enum validation [\#369](https://github.com/networknt/light-rest-4j/pull/369) ([stevehu](https://github.com/stevehu))
- fixes \#366 update test values.yml to set baise.enabled to true [\#367](https://github.com/networknt/light-rest-4j/pull/367) ([stevehu](https://github.com/stevehu))
- fixes \#364 Split unified-config for UnifiedSecurityHandle to share wi… [\#365](https://github.com/networknt/light-rest-4j/pull/365) ([stevehu](https://github.com/stevehu))
- [pre-commit.ci] pre-commit autoupdate [\#363](https://github.com/networknt/light-rest-4j/pull/363) ([pre-commit-ci](https://github.com/apps/pre-commit-ci))
- fixes \#361 add openapi-inject into the map with key adm in multiple s… [\#362](https://github.com/networknt/light-rest-4j/pull/362) ([stevehu](https://github.com/stevehu))
- fixes \#359 Allow the openapi.yaml to be missing so that openapi-injec… [\#360](https://github.com/networknt/light-rest-4j/pull/360) ([stevehu](https://github.com/stevehu))


## [2.1.33](https://github.com/networknt/light-rest-4j/tree/2.1.33) (2024-03-31)


**Merged pull requests:**


- fixes \#356 split openapi-config module from openapi-meta [\#357](https://github.com/networknt/light-rest-4j/pull/357) ([stevehu](https://github.com/stevehu))


## [2.1.32](https://github.com/networknt/light-rest-4j/tree/2.1.32) (2024-02-27)


**Merged pull requests:**


- fixes \#354 update UnifiedSecurityConfig to support JSON string pathPr… [\#355](https://github.com/networknt/light-rest-4j/pull/355) ([stevehu](https://github.com/stevehu))
- [pre-commit.ci] pre-commit autoupdate [\#353](https://github.com/networknt/light-rest-4j/pull/353) ([pre-commit-ci](https://github.com/apps/pre-commit-ci))
- fixes \#351 add pre-commit hook and apply it [\#352](https://github.com/networknt/light-rest-4j/pull/352) ([stevehu](https://github.com/stevehu))
- fixes \#349 UnifiedSecurityHandler should check each handler isEnabled… [\#350](https://github.com/networknt/light-rest-4j/pull/350) ([stevehu](https://github.com/stevehu))
- fixes \#347 Use NoneDecryptedInstance to load the config for registerM… [\#348](https://github.com/networknt/light-rest-4j/pull/348) ([stevehu](https://github.com/stevehu))
- fixes \#345 openapi-validator.skipBodyValidation not working as expected [\#346](https://github.com/networknt/light-rest-4j/pull/346) ([stevehu](https://github.com/stevehu))


## [2.1.31](https://github.com/networknt/light-rest-4j/tree/2.1.31) (2024-01-16)


**Merged pull requests:**


- fixes \#343 Fix all test cases with another server2 for the Jwks [\#344](https://github.com/networknt/light-rest-4j/pull/344) ([stevehu](https://github.com/stevehu))
- fixes \#341 disable two more test cases as they are not stable [\#342](https://github.com/networknt/light-rest-4j/pull/342) ([stevehu](https://github.com/stevehu))
- fixes \#339 update test cases to use jwk endpoint instead of 509 certf… [\#340](https://github.com/networknt/light-rest-4j/pull/340) ([stevehu](https://github.com/stevehu))
- fixes \#337 split ValidatorConfig into another module [\#338](https://github.com/networknt/light-rest-4j/pull/338) ([stevehu](https://github.com/stevehu))
- fixes \#334 update config class to support conversion from string to i… [\#335](https://github.com/networknt/light-rest-4j/pull/335) ([stevehu](https://github.com/stevehu))


## [2.1.30](https://github.com/networknt/light-rest-4j/tree/2.1.30) (2023-11-21)


**Merged pull requests:**




## [2.1.29](https://github.com/networknt/light-rest-4j/tree/2.1.29) (2023-11-19)


**Merged pull requests:**


- fixes \#332 Ignore the SwtVerifyHandlerTest as it is frozen sometimes [\#333](https://github.com/networknt/light-rest-4j/pull/333) ([stevehu](https://github.com/stevehu))
- fixes \#330 refactor module registry to add config name [\#331](https://github.com/networknt/light-rest-4j/pull/331) ([stevehu](https://github.com/stevehu))
- fixes \#328 sync the openapi-security.yml with the security.yml in lig… [\#329](https://github.com/networknt/light-rest-4j/pull/329) ([stevehu](https://github.com/stevehu))
- fixes \#325 add values.yml for service.yml and cache.yml for the jwk a… [\#326](https://github.com/networknt/light-rest-4j/pull/326) ([stevehu](https://github.com/stevehu))
- fixes \#323 Add info log and trace log in the OpenApiHandler contructor [\#324](https://github.com/networknt/light-rest-4j/pull/324) ([stevehu](https://github.com/stevehu))


## [2.1.28](https://github.com/networknt/light-rest-4j/tree/2.1.28) (2023-10-24)


**Merged pull requests:**


- fixes \#321 move the ContentType from http-string to common [\#322](https://github.com/networknt/light-rest-4j/pull/322) ([stevehu](https://github.com/stevehu))
- fixes \#319 environment variables cannot overwrite config values if it… [\#320](https://github.com/networknt/light-rest-4j/pull/320) ([stevehu](https://github.com/stevehu))


## [2.1.27](https://github.com/networknt/light-rest-4j/tree/2.1.27) (2023-10-04)


**Merged pull requests:**


- fixes \#317 disable HTTP/2 for SwtVerifyHandlerTest as the test server… [\#318](https://github.com/networknt/light-rest-4j/pull/318) ([stevehu](https://github.com/stevehu))
- fixes \#315 replacd deprecated getRequestCcookies to requestCookies [\#316](https://github.com/networknt/light-rest-4j/pull/316) ([stevehu](https://github.com/stevehu))


## [2.1.26](https://github.com/networknt/light-rest-4j/tree/2.1.26) (2023-08-17)


**Merged pull requests:**


## [2.1.25](https://github.com/networknt/light-rest-4j/tree/2.1.25) (2023-08-08)


**Merged pull requests:**




## [2.1.24](https://github.com/networknt/light-rest-4j/tree/2.1.24) (2023-08-07)


**Merged pull requests:**


- fixes \#313 add a new test case for SwtVerifyHandler to pass the clien… [\#314](https://github.com/networknt/light-rest-4j/pull/314) ([stevehu](https://github.com/stevehu))
- fixes \#311 swt introspection to use request headers for clientId andd… [\#312](https://github.com/networknt/light-rest-4j/pull/312) ([stevehu](https://github.com/stevehu))


## [2.1.23](https://github.com/networknt/light-rest-4j/tree/2.1.23) (2023-07-11)


**Merged pull requests:**


- fixes \#309 NPE with request path is not in the defined specs for mult… [\#310](https://github.com/networknt/light-rest-4j/pull/310) ([stevehu](https://github.com/stevehu))


## [2.1.22](https://github.com/networknt/light-rest-4j/tree/2.1.22) (2023-06-22)


**Merged pull requests:**


- fixes \#306 change the body attachment key from AttachmentConstants [\#307](https://github.com/networknt/light-rest-4j/pull/307) ([stevehu](https://github.com/stevehu))


## [2.1.21](https://github.com/networknt/light-rest-4j/tree/2.1.21) (2023-06-22)


**Merged pull requests:**


- fixes \#306 change the body attachment key from AttachmentConstants [\#307](https://github.com/networknt/light-rest-4j/pull/307) ([stevehu](https://github.com/stevehu))


## [2.1.20](https://github.com/networknt/light-rest-4j/tree/2.1.20) (2023-06-17)


**Merged pull requests:**


## [2.1.19](https://github.com/networknt/light-rest-4j/tree/2.1.19) (2023-06-05)


**Merged pull requests:**




## [2.1.18](https://github.com/networknt/light-rest-4j/tree/2.1.18) (2023-05-06)


**Merged pull requests:**




## [2.1.17](https://github.com/networknt/light-rest-4j/tree/2.1.17) (2023-05-05)


**Merged pull requests:**


## [2.1.16](https://github.com/networknt/light-rest-4j/tree/2.1.16) (2023-04-28)


**Merged pull requests:**


- fixes \#303 update JwtVerifyHandler and SwtVerifyHandler to return fal… [\#304](https://github.com/networknt/light-rest-4j/pull/304) ([stevehu](https://github.com/stevehu))


## [2.1.15](https://github.com/networknt/light-rest-4j/tree/2.1.15) (2023-04-19)


**Merged pull requests:**


- fixing openapi inject yml [\#302](https://github.com/networknt/light-rest-4j/pull/302) ([Debashisa](https://github.com/Debashisa))
## [2.1.14](https://github.com/networknt/light-rest-4j/tree/2.1.14) (2023-04-19)


**Merged pull requests:**




## [2.1.13](https://github.com/networknt/light-rest-4j/tree/2.1.13) (2023-04-19)


**Merged pull requests:**


- fixing openapi inject yml [\#302](https://github.com/networknt/light-rest-4j/pull/302) ([Debashisa](https://github.com/Debashisa))
## [2.1.12](https://github.com/networknt/light-rest-4j/tree/2.1.12) (2023-04-14)


**Merged pull requests:**


- fixes \#300 return immediately after the missing token with WWW-Authen… [\#301](https://github.com/networknt/light-rest-4j/pull/301) ([stevehu](https://github.com/stevehu))
- added open api inject to include replay end point [\#299](https://github.com/networknt/light-rest-4j/pull/299) ([Debashisa](https://github.com/Debashisa))


## [2.1.11](https://github.com/networknt/light-rest-4j/tree/2.1.11) (2023-04-10)


**Merged pull requests:**


## [2.1.10](https://github.com/networknt/light-rest-4j/tree/2.1.10) (2023-04-06)


**Merged pull requests:**


- fixes \#297 update unified security to return WWW-Authenticate header … [\#298](https://github.com/networknt/light-rest-4j/pull/298) ([stevehu](https://github.com/stevehu))
## [2.1.9](https://github.com/networknt/light-rest-4j/tree/2.1.9) (2023-03-30)


**Merged pull requests:**


- fixes \#295 update test config secret with AutoAESSaltDecryptor version [\#296](https://github.com/networknt/light-rest-4j/pull/296) ([stevehu](https://github.com/stevehu))
- fixes \#293 update JwtVerifyHandler and SwtVerifyHandler to populate i… [\#294](https://github.com/networknt/light-rest-4j/pull/294) ([stevehu](https://github.com/stevehu))
- fixes \#291 update the openapi-inject to ensure it is valid from swagg… [\#292](https://github.com/networknt/light-rest-4j/pull/292) ([stevehu](https://github.com/stevehu))
- fixes \#289 update unified security to support both jwt and swt for be… [\#290](https://github.com/networknt/light-rest-4j/pull/290) ([stevehu](https://github.com/stevehu))


## [2.1.8](https://github.com/networknt/light-rest-4j/tree/2.1.8) (2023-03-06)


**Merged pull requests:**


- fixes \#287 update the security.yml to add passThroughClaims [\#288](https://github.com/networknt/light-rest-4j/pull/288) ([stevehu](https://github.com/stevehu))
- fixes \#285 make enableVerifySwt to false by default in openapi-securi… [\#286](https://github.com/networknt/light-rest-4j/pull/286) ([stevehu](https://github.com/stevehu))
- fixes \#283 add SwtVerifyHandler and test case to support token info i… [\#284](https://github.com/networknt/light-rest-4j/pull/284) ([stevehu](https://github.com/stevehu))
## [2.1.7](https://github.com/networknt/light-rest-4j/tree/2.1.7) (2023-02-14)


**Merged pull requests:**


- fixes \#281 separate the authorization header null and less than 6 [\#282](https://github.com/networknt/light-rest-4j/pull/282) ([stevehu](https://github.com/stevehu))


## [2.1.6](https://github.com/networknt/light-rest-4j/tree/2.1.6) (2023-02-06)


**Merged pull requests:**


- fixes \#278 overwrite the basePath from handler.yml if it is not null [\#280](https://github.com/networknt/light-rest-4j/pull/280) ([stevehu](https://github.com/stevehu))
- basePath property fix [\#279](https://github.com/networknt/light-rest-4j/pull/279) ([KalevGonvick](https://github.com/KalevGonvick))
- fixes \#276 remove unused debug statement in UnifiedSecurityHandler [\#277](https://github.com/networknt/light-rest-4j/pull/277) ([stevehu](https://github.com/stevehu))
- fixes \#274 update unified security handler to handle the basic and ap… [\#275](https://github.com/networknt/light-rest-4j/pull/275) ([stevehu](https://github.com/stevehu))
## [2.1.5](https://github.com/networknt/light-rest-4j/tree/2.1.5) (2023-01-04)


**Merged pull requests:**


- fixes \#272 Return an error message if the authorization header is an … [\#273](https://github.com/networknt/light-rest-4j/pull/273) ([stevehu](https://github.com/stevehu))
- fixes \#270 update the UnifiedSecurityHandler to register with the rig… [\#271](https://github.com/networknt/light-rest-4j/pull/271) ([stevehu](https://github.com/stevehu))
- fixes \#268 Add a UnifiedSecurityHandler for light-gateway [\#269](https://github.com/networknt/light-rest-4j/pull/269) ([stevehu](https://github.com/stevehu))
- fixes \#266 add skipVerifyScopeWithoutSpec flag to openapi-security.yml [\#267](https://github.com/networknt/light-rest-4j/pull/267) ([stevehu](https://github.com/stevehu))
- fixes \#264 add ignoreInvalidPath flag to OpenApiHandler config [\#265](https://github.com/networknt/light-rest-4j/pull/265) ([stevehu](https://github.com/stevehu))
- fixes \#262 update openapi-security.yml to add jwtCacheFullSize [\#263](https://github.com/networknt/light-rest-4j/pull/263) ([stevehu](https://github.com/stevehu))
- fixes \#260 update the openapi-inject.yml to have the placeholder serv… [\#261](https://github.com/networknt/light-rest-4j/pull/261) ([stevehu](https://github.com/stevehu))
- Fixed casing issue + added some response /request flushing on error [\#259](https://github.com/networknt/light-rest-4j/pull/259) ([KalevGonvick](https://github.com/KalevGonvick))
## [2.1.4](https://github.com/networknt/light-rest-4j/tree/2.1.4) (2022-11-30)


**Merged pull requests:**


- fixes \#256 NPE when scope token is an empty string in JwtVerifyHandler [\#257](https://github.com/networknt/light-rest-4j/pull/257) ([stevehu](https://github.com/stevehu))
- fixes \#254 update the starts and ends to debug level [\#255](https://github.com/networknt/light-rest-4j/pull/255) ([stevehu](https://github.com/stevehu))
- fixes \#252 add debug for begin and end of middleware handler for perf… [\#253](https://github.com/networknt/light-rest-4j/pull/253) ([stevehu](https://github.com/stevehu))
- Issue250 [\#251](https://github.com/networknt/light-rest-4j/pull/251) ([stevehu](https://github.com/stevehu))
- fixes \#248 update JwtVerifyHandler to support config reload [\#249](https://github.com/networknt/light-rest-4j/pull/249) ([stevehu](https://github.com/stevehu))
- fixes \#246 change OpenApiHandler to make the OpenApiHandlerConfig static [\#247](https://github.com/networknt/light-rest-4j/pull/247) ([stevehu](https://github.com/stevehu))
- fixes \#244 update access-control to refactor the config class and add… [\#245](https://github.com/networknt/light-rest-4j/pull/245) ([stevehu](https://github.com/stevehu))
## [2.1.3](https://github.com/networknt/light-rest-4j/tree/2.1.3) (2022-11-10)


**Merged pull requests:**


- fixes \#241 change the substring to output only 10 chars [\#242](https://github.com/networknt/light-rest-4j/pull/242) ([stevehu](https://github.com/stevehu))
## [2.1.2](https://github.com/networknt/light-rest-4j/tree/2.1.2) (2022-10-22)


**Merged pull requests:**


- fixes \#238 skip the security for request path in skipPathPrefixes in … [\#239](https://github.com/networknt/light-rest-4j/pull/239) ([stevehu](https://github.com/stevehu))
- fixes \#236 update the openapi-inject.yml to add adm prefix for admin … [\#237](https://github.com/networknt/light-rest-4j/pull/237) ([stevehu](https://github.com/stevehu))
- Fix to /logger POST requestBody schema [\#235](https://github.com/networknt/light-rest-4j/pull/235) ([DiogoFKT](https://github.com/DiogoFKT))
- Issue231 [\#232](https://github.com/networknt/light-rest-4j/pull/232) ([stevehu](https://github.com/stevehu))
- Added h2c check [\#234](https://github.com/networknt/light-rest-4j/pull/234) ([KalevGonvick](https://github.com/KalevGonvick))
- fixes \#229 remove one trace statement to resolve the exception [\#230](https://github.com/networknt/light-rest-4j/pull/230) ([stevehu](https://github.com/stevehu))
- fixes \#225 pass in request path to verifyJwt to support mulitple OAut… [\#226](https://github.com/networknt/light-rest-4j/pull/226) ([stevehu](https://github.com/stevehu))
- fixes \#223 add a debug statement to the JWT verification handler to o… [\#224](https://github.com/networknt/light-rest-4j/pull/224) ([stevehu](https://github.com/stevehu))
- fixes \#221 update the JwtVerifierHandler to add more logging statements [\#222](https://github.com/networknt/light-rest-4j/pull/222) ([stevehu](https://github.com/stevehu))
- fixes \#219 update openapi-security.yml to use JsonWebKeySet for keyRe… [\#220](https://github.com/networknt/light-rest-4j/pull/220) ([stevehu](https://github.com/stevehu))
- fixes \#217 add providerId to the security.yml for oauth key service [\#218](https://github.com/networknt/light-rest-4j/pull/218) ([stevehu](https://github.com/stevehu))
- fixes \#215 update default openapi-validator.yml with openapi-validato… [\#216](https://github.com/networknt/light-rest-4j/pull/216) ([stevehu](https://github.com/stevehu))
- fixes \#213 update the JwtVerifierHandler to use SecurityConfig [\#214](https://github.com/networknt/light-rest-4j/pull/214) ([stevehu](https://github.com/stevehu))
- fixes \#211 allow basic authentication header or others to be wrapped … [\#212](https://github.com/networknt/light-rest-4j/pull/212) ([stevehu](https://github.com/stevehu))
- fixes \#209 add default dummy openapi.yml to ensure that inject works … [\#210](https://github.com/networknt/light-rest-4j/pull/210) ([stevehu](https://github.com/stevehu))
- fixes \#207 add a default openapi-inject for portal integration in ope… [\#208](https://github.com/networknt/light-rest-4j/pull/208) ([stevehu](https://github.com/stevehu))
- fixes \#205 update specui and add favicon handler to enhance the swagg… [\#206](https://github.com/networknt/light-rest-4j/pull/206) ([stevehu](https://github.com/stevehu))
## [2.1.1](https://github.com/networknt/light-rest-4j/tree/2.1.1) (2022-04-26)


**Merged pull requests:**


- fixes \#202 Update access control handler to return error if rule load… [\#203](https://github.com/networknt/light-rest-4j/pull/203) ([stevehu](https://github.com/stevehu))
- Issue1143 [\#201](https://github.com/networknt/light-rest-4j/pull/201) ([GavinChenYan](https://github.com/GavinChenYan))
- fixes \#199 add a new flag defaultDeny for acces-control.yml to define… [\#200](https://github.com/networknt/light-rest-4j/pull/200) ([stevehu](https://github.com/stevehu))
- fixes \#197 update the access-control to get service rule for fine-gra… [\#198](https://github.com/networknt/light-rest-4j/pull/198) ([stevehu](https://github.com/stevehu))
## [2.1.0](https://github.com/networknt/light-rest-4j/tree/2.1.0) (2022-02-27)


**Merged pull requests:**


- fixes \#193 move the openapi-helper to the openapi-parser project for … [\#194](https://github.com/networknt/light-rest-4j/pull/194) ([stevehu](https://github.com/stevehu))
- fixes \#191 Add method and path to the STATUS_METHOD_NOT_ALLOWED [\#192](https://github.com/networknt/light-rest-4j/pull/192) ([stevehu](https://github.com/stevehu))
- fixes \#189 update the openapi-security.yml in the test resource as a … [\#190](https://github.com/networknt/light-rest-4j/pull/190) ([stevehu](https://github.com/stevehu))
- fixes \#187 Add rest access-control module for fine-grained authorizat… [\#188](https://github.com/networknt/light-rest-4j/pull/188) ([stevehu](https://github.com/stevehu))
- fixes \#185 patternize specification.yml and openapi-validator.yml [\#186](https://github.com/networknt/light-rest-4j/pull/186) ([stevehu](https://github.com/stevehu))


## [2.0.32](https://github.com/networknt/light-rest-4j/tree/2.0.32) (2021-10-19)


**Merged pull requests:**




## [2.0.31](https://github.com/networknt/light-rest-4j/tree/2.0.31) (2021-09-22)


**Merged pull requests:**


## [2.0.30](https://github.com/networknt/light-rest-4j/tree/2.0.30) (2021-08-23)


**Merged pull requests:**


## [2.0.29](https://github.com/networknt/light-rest-4j/tree/2.0.29) (2021-07-25)


**Merged pull requests:**


- fixes \#183 [\#184](https://github.com/networknt/light-rest-4j/pull/184) ([chenyan71](https://github.com/chenyan71))


## [2.0.28](https://github.com/networknt/light-rest-4j/tree/2.0.28) (2021-06-27)


**Merged pull requests:**


## [2.0.27](https://github.com/networknt/light-rest-4j/tree/2.0.27) (2021-05-25)


**Merged pull requests:**


- fixes \#181 update the basePath logic to make sure it is backward comp… [\#182](https://github.com/networknt/light-rest-4j/pull/182) ([stevehu](https://github.com/stevehu))
## [2.0.26](https://github.com/networknt/light-rest-4j/tree/2.0.26) (2021-04-27)


**Merged pull requests:**


- issue \#178 fixed tests due to handerl.yml is missing in the tests [\#180](https://github.com/networknt/light-rest-4j/pull/180) ([BalloonWen](https://github.com/BalloonWen))
- feat \#178 [\#179](https://github.com/networknt/light-rest-4j/pull/179) ([BalloonWen](https://github.com/BalloonWen))
## [2.0.25](https://github.com/networknt/light-rest-4j/tree/2.0.25) (2021-03-28)


**Merged pull requests:**


- fixes \#176 initialize the OpenApiHelper for the response validator [\#177](https://github.com/networknt/light-rest-4j/pull/177) ([stevehu](https://github.com/stevehu))


## [2.0.24](https://github.com/networknt/light-rest-4j/tree/2.0.24) (2021-02-24)


**Merged pull requests:**


- Bump version.jackson from 2.10.4 to 2.12.1 [\#175](https://github.com/networknt/light-rest-4j/pull/175) ([dependabot](https://github.com/apps/dependabot))
- issue \#173 move JwtVerifier from static block to constructor [\#174](https://github.com/networknt/light-rest-4j/pull/174) ([BalloonWen](https://github.com/BalloonWen))
- fixes \#171 update the JwtVerifierHandler to make sure the module regi… [\#172](https://github.com/networknt/light-rest-4j/pull/172) ([stevehu](https://github.com/stevehu))
- inject additional spec to origin spec at the start up [\#170](https://github.com/networknt/light-rest-4j/pull/170) ([BalloonWen](https://github.com/BalloonWen))
## [2.0.23](https://github.com/networknt/light-rest-4j/tree/2.0.23) (2021-01-29)


**Merged pull requests:**


- fixes \#167 remove the primary and secondary keystore for jwt [\#168](https://github.com/networknt/light-rest-4j/pull/168) ([stevehu](https://github.com/stevehu))
- issue \#163 remove duplicate logging for status [\#164](https://github.com/networknt/light-rest-4j/pull/164) ([BalloonWen](https://github.com/BalloonWen))
## [2.0.22](https://github.com/networknt/light-rest-4j/tree/2.0.22) (2020-12-22)


**Merged pull requests:**


- Fix/\#160 audit [\#161](https://github.com/networknt/light-rest-4j/pull/161) ([BalloonWen](https://github.com/BalloonWen))
- fixes \#158 make OpenApiHelper a singleton with an init method and loa… [\#159](https://github.com/networknt/light-rest-4j/pull/159) ([stevehu](https://github.com/stevehu))
- issue-\#156 [\#157](https://github.com/networknt/light-rest-4j/pull/157) ([BalloonWen](https://github.com/BalloonWen))
- fixes \#154 splite openapi-meta to move specification parser to openap… [\#155](https://github.com/networknt/light-rest-4j/pull/155) ([stevehu](https://github.com/stevehu))
- issue-\#152 [\#153](https://github.com/networknt/light-rest-4j/pull/153) ([BalloonWen](https://github.com/BalloonWen))


## [2.0.21](https://github.com/networknt/light-rest-4j/tree/2.0.21) (2020-11-25)


**Merged pull requests:**


- fixes \#150 support cid uid for client_id and user_id for some jwt tokens [\#151](https://github.com/networknt/light-rest-4j/pull/151) ([stevehu](https://github.com/stevehu))


## [2.0.20](https://github.com/networknt/light-rest-4j/tree/2.0.20) (2020-11-05)


**Merged pull requests:**


- fixes \#148 update the JwtVerifierHandler to use SCOPE_STRING and SCP_… [\#149](https://github.com/networknt/light-rest-4j/pull/149) ([stevehu](https://github.com/stevehu))
- fixes \#146 resolved a typo in the merged PR for the scp claim [\#147](https://github.com/networknt/light-rest-4j/pull/147) ([stevehu](https://github.com/stevehu))
- Adding support for scp claim in addition to scope claim for scopes [\#145](https://github.com/networknt/light-rest-4j/pull/145) ([jaswalkiranavtar](https://github.com/jaswalkiranavtar))
## [2.0.19](https://github.com/networknt/light-rest-4j/tree/2.0.19) (2020-11-01)


**Merged pull requests:**


- fixes \#142 get callerId from the header and put it into the auditInfo… [\#143](https://github.com/networknt/light-rest-4j/pull/143) ([stevehu](https://github.com/stevehu))
- Bump junit from 4.12 to 4.13.1 [\#141](https://github.com/networknt/light-rest-4j/pull/141) ([dependabot](https://github.com/apps/dependabot))
## [2.0.18](https://github.com/networknt/light-rest-4j/tree/2.0.18) (2020-10-01)


**Merged pull requests:**




## [2.0.17](https://github.com/networknt/light-rest-4j/tree/2.0.17) (2020-08-28)


**Merged pull requests:**


## [2.0.16](https://github.com/networknt/light-rest-4j/tree/2.0.16) (2020-08-01)


**Merged pull requests:**


- fixes \#139 remove the un-used AuditHandler import from JwtVerifyHandler [\#140](https://github.com/networknt/light-rest-4j/pull/140) ([stevehu](https://github.com/stevehu))
- fixes \#95 mark swagger 2.0 handlers deprecated in 1.6.x and remove in… [\#138](https://github.com/networknt/light-rest-4j/pull/138) ([stevehu](https://github.com/stevehu))
- fixes \#136 Scope verification doesnot work with two or more securityS… [\#137](https://github.com/networknt/light-rest-4j/pull/137) ([stevehu](https://github.com/stevehu))
## [2.0.15](https://github.com/networknt/light-rest-4j/tree/2.0.15) (2020-07-01)


**Merged pull requests:**


- fixes \#134 remove the temporary version.jackson-databind in the pom.xml [\#135](https://github.com/networknt/light-rest-4j/pull/135) ([stevehu](https://github.com/stevehu))
## [2.0.14](https://github.com/networknt/light-rest-4j/tree/2.0.14) (2020-05-29)


**Merged pull requests:**


- fixes \#131 disable an openapi-validator test case while upgrade to un… [\#133](https://github.com/networknt/light-rest-4j/pull/133) ([stevehu](https://github.com/stevehu))
- fixes \#129 disable a test case as undertow 2.0.30 breaks it [\#130](https://github.com/networknt/light-rest-4j/pull/130) ([stevehu](https://github.com/stevehu))
- fixes \#127 add keyResolver to openapi-security in test resource with … [\#128](https://github.com/networknt/light-rest-4j/pull/128) ([stevehu](https://github.com/stevehu))
## [2.0.13](https://github.com/networknt/light-rest-4j/tree/2.0.13) (2020-05-01)


**Merged pull requests:**


## [2.0.12](https://github.com/networknt/light-rest-4j/tree/2.0.12) (2020-03-31)


**Merged pull requests:**


- fixes \#125 update openapi-meta integration test [\#126](https://github.com/networknt/light-rest-4j/pull/126) ([stevehu](https://github.com/stevehu))
## [2.0.11](https://github.com/networknt/light-rest-4j/tree/2.0.11) (2020-02-29)


**Merged pull requests:**


- Issue/api 314: property name not displayed in error message [\#124](https://github.com/networknt/light-rest-4j/pull/124) ([santoshaherkar](https://github.com/santoshaherkar))
- Case insensitive lookup for deserialization type for header parameters [\#123](https://github.com/networknt/light-rest-4j/pull/123) ([miklish](https://github.com/miklish))
## [2.0.10](https://github.com/networknt/light-rest-4j/tree/2.0.10) (2020-01-31)


**Merged pull requests:**




## [2.0.9](https://github.com/networknt/light-rest-4j/tree/2.0.9) (2019-12-30)


**Merged pull requests:**


- fixes \#119 Status being overwritten by new implementation of setExcha… [\#120](https://github.com/networknt/light-rest-4j/pull/120) ([stevehu](https://github.com/stevehu))
## [2.0.8](https://github.com/networknt/light-rest-4j/tree/2.0.8) (2019-11-27)


**Merged pull requests:**


- fixes \#117 [\#118](https://github.com/networknt/light-rest-4j/pull/118) ([chenyan71](https://github.com/chenyan71))
- fixes \#115 update schemaValidator with a default SchemaValidatorConfig [\#116](https://github.com/networknt/light-rest-4j/pull/116) ([stevehu](https://github.com/stevehu))
## [2.0.7](https://github.com/networknt/light-rest-4j/tree/2.0.7) (2019-10-26)


**Merged pull requests:**


## [2.0.6](https://github.com/networknt/light-rest-4j/tree/2.0.6) (2019-09-13)


**Merged pull requests:**


- Fixes \#113 - Support parameterization of handling nullable fields [\#114](https://github.com/networknt/light-rest-4j/pull/114) ([ddobrin](https://github.com/ddobrin))
- fixes \#111 Exit the application if swagger.json is not loaded success… [\#112](https://github.com/networknt/light-rest-4j/pull/112) ([stevehu](https://github.com/stevehu))
- fixes \#109 output clear error message when swagger 2.0 specification … [\#110](https://github.com/networknt/light-rest-4j/pull/110) ([stevehu](https://github.com/stevehu))
## [2.0.5](https://github.com/networknt/light-rest-4j/tree/2.0.5) (2019-08-30)


**Merged pull requests:**


- fixes \#103 replace JwtHelper with JwtVerifier to remove dependency to… [\#104](https://github.com/networknt/light-rest-4j/pull/104) ([stevehu](https://github.com/stevehu))


## [2.0.4](https://github.com/networknt/light-rest-4j/tree/2.0.4) (2019-08-16)


**Merged pull requests:**


- fixes \#101 upgrade jackson-databind to 2.9.9.3 [\#102](https://github.com/networknt/light-rest-4j/pull/102) ([stevehu](https://github.com/stevehu))
- fix cookie tests - \#97 [\#100](https://github.com/networknt/light-rest-4j/pull/100) ([dz-1](https://github.com/dz-1))
- fixes \#97 comment out the cookie array value test cases [\#98](https://github.com/networknt/light-rest-4j/pull/98) ([stevehu](https://github.com/stevehu))
## [2.0.3](https://github.com/networknt/light-rest-4j/tree/2.0.3) (2019-07-31)


**Merged pull requests:**




## [2.0.2](https://github.com/networknt/light-rest-4j/tree/2.0.2) (2019-07-10)


**Merged pull requests:**


## [2.0.1](https://github.com/networknt/light-rest-4j/tree/2.0.1) (2019-06-13)


**Merged pull requests:**


- Add deserialization and validation of parameters - \#67 [\#88](https://github.com/networknt/light-rest-4j/pull/88) ([dz-1](https://github.com/dz-1))
- fixes \#92 add both release and snapshot repositories [\#93](https://github.com/networknt/light-rest-4j/pull/93) ([stevehu](https://github.com/stevehu))
- Fix/\#145 query parameter [\#91](https://github.com/networknt/light-rest-4j/pull/91) ([jiachen1120](https://github.com/jiachen1120))
- Feat/response validation in ValidatorHandler [\#90](https://github.com/networknt/light-rest-4j/pull/90) ([BalloonWen](https://github.com/BalloonWen))
- fixes \#86 A java doc issue in the ResponseValidator [\#87](https://github.com/networknt/light-rest-4j/pull/87) ([stevehu](https://github.com/stevehu))
- fixes \#84 change light-4j modules version to version.light-4j [\#85](https://github.com/networknt/light-rest-4j/pull/85) ([stevehu](https://github.com/stevehu))
- Pass response validation when no necessary to valid [\#77](https://github.com/networknt/light-rest-4j/pull/77) ([jiachen1120](https://github.com/jiachen1120))
- Issue81 [\#82](https://github.com/networknt/light-rest-4j/pull/82) ([stevehu](https://github.com/stevehu))
- fixes \#79 add NOTICE for license and copyright of dependencies [\#80](https://github.com/networknt/light-rest-4j/pull/80) ([stevehu](https://github.com/stevehu))
## [1.5.32](https://github.com/networknt/light-rest-4j/tree/1.5.32) (2019-03-19)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.31...1.5.32)

**Closed issues:**

- skip body validation if body parser is not wired in the request chain [\#74](https://github.com/networknt/light-rest-4j/issues/74)

**Merged pull requests:**

- fixes \#74 skip body validation if body parser is not wired in the req… [\#75](https://github.com/networknt/light-rest-4j/pull/75) ([stevehu](https://github.com/stevehu))

## [1.5.31](https://github.com/networknt/light-rest-4j/tree/1.5.31) (2019-02-21)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.30...1.5.31)

## [1.5.30](https://github.com/networknt/light-rest-4j/tree/1.5.30) (2019-02-21)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.29...1.5.30)

**Implemented enhancements:**

- Validate a REST API response against the Swagger/OpenAPI spec [\#27](https://github.com/networknt/light-rest-4j/issues/27)

**Closed issues:**

- openapi helper throws an exception when servers not defined [\#62](https://github.com/networknt/light-rest-4j/issues/62)

## [1.5.29](https://github.com/networknt/light-rest-4j/tree/1.5.29) (2019-02-16)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.28...1.5.29)

**Closed issues:**

- JwtVerifyHandler needs to handle properly the value returned by the Config module [\#70](https://github.com/networknt/light-rest-4j/issues/70)

**Merged pull requests:**

- Including some dependencies that are failing the build when executed in a build server [\#73](https://github.com/networknt/light-rest-4j/pull/73) ([NicholasAzar](https://github.com/NicholasAzar))
- fixes the wrong test as the header maximum validation is working [\#72](https://github.com/networknt/light-rest-4j/pull/72) ([stevehu](https://github.com/stevehu))
- JwtVerifyHandler fix - fixes \#70 [\#71](https://github.com/networknt/light-rest-4j/pull/71) ([ddobrin](https://github.com/ddobrin))
- added Response Validator to validate response content [\#69](https://github.com/networknt/light-rest-4j/pull/69) ([BalloonWen](https://github.com/BalloonWen))
- Fixed validation of path parameters and query parameters [\#68](https://github.com/networknt/light-rest-4j/pull/68) ([jiachen1120](https://github.com/jiachen1120))

## [1.5.28](https://github.com/networknt/light-rest-4j/tree/1.5.28) (2019-01-13)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.27...1.5.28)

## [1.5.27](https://github.com/networknt/light-rest-4j/tree/1.5.27) (2019-01-12)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/2.0.0-BETA2...1.5.27)

## [2.0.0-BETA2](https://github.com/networknt/light-rest-4j/tree/2.0.0-BETA2) (2018-12-30)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.25...2.0.0-BETA2)

## [1.5.25](https://github.com/networknt/light-rest-4j/tree/1.5.25) (2018-12-24)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.24...1.5.25)

## [1.5.24](https://github.com/networknt/light-rest-4j/tree/1.5.24) (2018-12-15)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.23...1.5.24)

**Fixed bugs:**

- OpenAPI validation does not fail when incorrect types are passed in the Request Body [\#64](https://github.com/networknt/light-rest-4j/issues/64)

**Merged pull requests:**

- made changes based on comments of https://github.com/networknt/light-rest-4j/pull/65 [\#66](https://github.com/networknt/light-rest-4j/pull/66) ([BalloonWen](https://github.com/BalloonWen))
- Fixed \#64 [\#65](https://github.com/networknt/light-rest-4j/pull/65) ([BalloonWen](https://github.com/BalloonWen))

## [1.5.23](https://github.com/networknt/light-rest-4j/tree/1.5.23) (2018-12-01)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.22...1.5.23)

**Merged pull requests:**

- OpenApiHelper class will not fail when the optional servers section is not provided [\#63](https://github.com/networknt/light-rest-4j/pull/63) ([zabooma](https://github.com/zabooma))

## [1.5.22](https://github.com/networknt/light-rest-4j/tree/1.5.22) (2018-11-10)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.21...1.5.22)

**Closed issues:**

- Configured class: com.foo.reportListener.handler.SpecYamlGetHandler has not been found [\#61](https://github.com/networknt/light-rest-4j/issues/61)

## [1.5.21](https://github.com/networknt/light-rest-4j/tree/1.5.21) (2018-10-26)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.20...1.5.21)

**Implemented enhancements:**

- add an endpoint to serve swagger-ui for manual testing [\#30](https://github.com/networknt/light-rest-4j/issues/30)

## [1.5.20](https://github.com/networknt/light-rest-4j/tree/1.5.20) (2018-10-05)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.19...1.5.20)

**Closed issues:**

- Handler needs to properly escape characters in the Status description [\#60](https://github.com/networknt/light-rest-4j/issues/60)
- update default validator.yml and security.yml to framework specific [\#59](https://github.com/networknt/light-rest-4j/issues/59)
- schema validation does not work for boolean query parameter [\#57](https://github.com/networknt/light-rest-4j/issues/57)

## [1.5.19](https://github.com/networknt/light-rest-4j/tree/1.5.19) (2018-09-22)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.18...1.5.19)

**Closed issues:**

- openapi-validator doesnot validate enum values from the specification [\#56](https://github.com/networknt/light-rest-4j/issues/56)
- upgrade to the new open-parser api for openapi-validator [\#54](https://github.com/networknt/light-rest-4j/issues/54)
- switch to http-string module for HttpString headers constants [\#53](https://github.com/networknt/light-rest-4j/issues/53)
- Error parsing openapi spec when objects depend on eachother [\#52](https://github.com/networknt/light-rest-4j/issues/52)
- support YAML format for the specification in OpenAPI framework [\#51](https://github.com/networknt/light-rest-4j/issues/51)

**Merged pull requests:**

- Implements `OpenApiEndpointSource` and `SwaggerEndpointSource` which … [\#55](https://github.com/networknt/light-rest-4j/pull/55) ([logi](https://github.com/logi))

## [1.5.18](https://github.com/networknt/light-rest-4j/tree/1.5.18) (2018-08-16)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.17...1.5.18)

**Closed issues:**

- Fix issue causing null pointer exception when required field missing from requestBody [\#48](https://github.com/networknt/light-rest-4j/issues/48)
- flatten the config files into the same directory for k8s [\#47](https://github.com/networknt/light-rest-4j/issues/47)
- support specific swagger or openapi security and validator configuration [\#45](https://github.com/networknt/light-rest-4j/issues/45)
- upgrade to undertow 2.0.11.Final [\#44](https://github.com/networknt/light-rest-4j/issues/44)

**Merged pull requests:**

- Fixing issue causing required field to be required in requestBody [\#49](https://github.com/networknt/light-rest-4j/pull/49) ([NicholasAzar](https://github.com/NicholasAzar))
- fixes \#45 support specific swagger or openapi security and validator … [\#46](https://github.com/networknt/light-rest-4j/pull/46) ([stevehu](https://github.com/stevehu))

## [1.5.17](https://github.com/networknt/light-rest-4j/tree/1.5.17) (2018-07-15)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.16...1.5.17)

## [1.5.16](https://github.com/networknt/light-rest-4j/tree/1.5.16) (2018-06-19)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.15...1.5.16)

## [1.5.15](https://github.com/networknt/light-rest-4j/tree/1.5.15) (2018-06-18)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.14...1.5.15)

**Closed issues:**

- remove basic security for this release as it has some issues with Maven Central [\#43](https://github.com/networknt/light-rest-4j/issues/43)
- switch to default setExchangeStatus method for errors [\#42](https://github.com/networknt/light-rest-4j/issues/42)
- add basic security module for basic authentication [\#41](https://github.com/networknt/light-rest-4j/issues/41)
- remove version for jose4j in sub modules [\#40](https://github.com/networknt/light-rest-4j/issues/40)

## [1.5.14](https://github.com/networknt/light-rest-4j/tree/1.5.14) (2018-05-19)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.13...1.5.14)

**Closed issues:**

- update VerifyJwt signature and security.yml [\#39](https://github.com/networknt/light-rest-4j/issues/39)
- populate subject claims and access claims in openapi security [\#38](https://github.com/networknt/light-rest-4j/issues/38)
- Log the validation error in logs In error Level [\#37](https://github.com/networknt/light-rest-4j/issues/37)

## [1.5.13](https://github.com/networknt/light-rest-4j/tree/1.5.13) (2018-04-20)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.12...1.5.13)

**Fixed bugs:**

- openapi schema validator resolves references incorrectly [\#36](https://github.com/networknt/light-rest-4j/issues/36)

## [1.5.12](https://github.com/networknt/light-rest-4j/tree/1.5.12) (2018-04-08)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.11...1.5.12)

**Closed issues:**

- remove consul and zookeeper dependencies [\#35](https://github.com/networknt/light-rest-4j/issues/35)
- upgrade jackson to 2.9.5 and swagger-parser to 1.0.34 [\#34](https://github.com/networknt/light-rest-4j/issues/34)

## [1.5.11](https://github.com/networknt/light-rest-4j/tree/1.5.11) (2018-03-31)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.10...1.5.11)

**Implemented enhancements:**

- support parameters validation in path item object  [\#33](https://github.com/networknt/light-rest-4j/issues/33)

**Closed issues:**

- remove docs folder as all documents moved to light-doc [\#32](https://github.com/networknt/light-rest-4j/issues/32)

## [1.5.10](https://github.com/networknt/light-rest-4j/tree/1.5.10) (2018-03-02)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.9...1.5.10)

**Closed issues:**

- add subject\_claims and access\_claims in auditInfo attachment [\#31](https://github.com/networknt/light-rest-4j/issues/31)

## [1.5.9](https://github.com/networknt/light-rest-4j/tree/1.5.9) (2018-02-21)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.8...1.5.9)

**Closed issues:**

- update travis CI to only build master branch [\#29](https://github.com/networknt/light-rest-4j/issues/29)
- upgrade json-schema-validator to 0.1.15 [\#28](https://github.com/networknt/light-rest-4j/issues/28)

## [1.5.8](https://github.com/networknt/light-rest-4j/tree/1.5.8) (2018-02-03)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.7...1.5.8)

## [1.5.7](https://github.com/networknt/light-rest-4j/tree/1.5.7) (2018-01-09)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.6...1.5.7)

## [1.5.6](https://github.com/networknt/light-rest-4j/tree/1.5.6) (2017-12-28)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.4...1.5.6)

**Closed issues:**

- Update default security.yml in openapi-security and swagger-security [\#26](https://github.com/networknt/light-rest-4j/issues/26)
- Maven build warnings  [\#25](https://github.com/networknt/light-rest-4j/issues/25)

## [1.5.4](https://github.com/networknt/light-rest-4j/tree/1.5.4) (2017-11-21)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.1...1.5.4)

**Closed issues:**

- Switch OpenAPI 3.0 specification file from yaml to json for framework input [\#24](https://github.com/networknt/light-rest-4j/issues/24)
- Support OpenAPI 3.0 specification format [\#23](https://github.com/networknt/light-rest-4j/issues/23)

## [1.5.1](https://github.com/networknt/light-rest-4j/tree/1.5.1) (2017-11-09)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.5.0...1.5.1)

**Closed issues:**

- com.fizzed.rocker.runtime.RockerRuntime - Rocker template reloading not activated [\#22](https://github.com/networknt/light-rest-4j/issues/22)

**Merged pull requests:**

- Fix for case when swagger.getBasePath is "/" [\#21](https://github.com/networknt/light-rest-4j/pull/21) ([chaudhryfaisal](https://github.com/chaudhryfaisal))

## [1.5.0](https://github.com/networknt/light-rest-4j/tree/1.5.0) (2017-10-21)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.4.6...1.5.0)

**Closed issues:**

- Upgrade dependencies and add maven-version [\#20](https://github.com/networknt/light-rest-4j/issues/20)

## [1.4.6](https://github.com/networknt/light-rest-4j/tree/1.4.6) (2017-09-22)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.4.5...1.4.6)

**Closed issues:**

- Make swagger-validator aware of body parser enabled or not [\#19](https://github.com/networknt/light-rest-4j/issues/19)

## [1.4.5](https://github.com/networknt/light-rest-4j/tree/1.4.5) (2017-09-22)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.4.4...1.4.5)

## [1.4.4](https://github.com/networknt/light-rest-4j/tree/1.4.4) (2017-09-21)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.4.3...1.4.4)

**Closed issues:**

- The swagger-validator has hard dependency on BodyHandler to parse the body to object into attachement [\#18](https://github.com/networknt/light-rest-4j/issues/18)

## [1.4.3](https://github.com/networknt/light-rest-4j/tree/1.4.3) (2017-09-10)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.4.2...1.4.3)

## [1.4.2](https://github.com/networknt/light-rest-4j/tree/1.4.2) (2017-08-31)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.4.1...1.4.2)

## [1.4.1](https://github.com/networknt/light-rest-4j/tree/1.4.1) (2017-08-30)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.4.0...1.4.1)

**Closed issues:**

- Upgrade Undertow and Jackson to the newer version [\#17](https://github.com/networknt/light-rest-4j/issues/17)

## [1.4.0](https://github.com/networknt/light-rest-4j/tree/1.4.0) (2017-08-22)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.3.5...1.4.0)

**Closed issues:**

- Switch from Client to Http2Client in test cases and remove dependency for apache httpclient [\#16](https://github.com/networknt/light-rest-4j/issues/16)
- Merge petstore example from light-4j to light-rest-4j document site [\#15](https://github.com/networknt/light-rest-4j/issues/15)
- Upgrade to Undertow 1.4.18.Final and remove dependency on JsonPath [\#14](https://github.com/networknt/light-rest-4j/issues/14)
- Fix HTTP 404 on documentation [\#13](https://github.com/networknt/light-rest-4j/issues/13)

## [1.3.5](https://github.com/networknt/light-rest-4j/tree/1.3.5) (2017-08-01)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.3.4...1.3.5)

## [1.3.4](https://github.com/networknt/light-rest-4j/tree/1.3.4) (2017-07-08)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.3.3...1.3.4)

**Closed issues:**

- Log error in JwtVerifyHandler if error response goes back to consumer. [\#12](https://github.com/networknt/light-rest-4j/issues/12)

## [1.3.3](https://github.com/networknt/light-rest-4j/tree/1.3.3) (2017-06-14)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.3.2...1.3.3)

**Fixed bugs:**

- client\_id and user\_id are not populated when auditInfo is not null [\#11](https://github.com/networknt/light-rest-4j/issues/11)

## [1.3.2](https://github.com/networknt/light-rest-4j/tree/1.3.2) (2017-06-14)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.3.1...1.3.2)

**Closed issues:**

- Upgrade json-schema-validator to 0.1.7 [\#10](https://github.com/networknt/light-rest-4j/issues/10)
- Remove response validator and description in validator.yml and ValidatorConfig object [\#9](https://github.com/networknt/light-rest-4j/issues/9)
- Populate auditInfo map object in exchange from swagger-meta and swagger-security for metrics [\#8](https://github.com/networknt/light-rest-4j/issues/8)

## [1.3.1](https://github.com/networknt/light-rest-4j/tree/1.3.1) (2017-06-03)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.3.0...1.3.1)

**Closed issues:**

- Add comments and update docs [\#7](https://github.com/networknt/light-rest-4j/issues/7)

## [1.3.0](https://github.com/networknt/light-rest-4j/tree/1.3.0) (2017-05-06)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.2.8...1.3.0)

**Closed issues:**

- Change project name to light-rest-4j from light-java-rest as java is a trademark of Oracle [\#6](https://github.com/networknt/light-rest-4j/issues/6)

## [1.2.8](https://github.com/networknt/light-rest-4j/tree/1.2.8) (2017-05-02)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.2.7...1.2.8)

**Closed issues:**

- Bump up scope mismatch log from debug to warn as it is security violation [\#5](https://github.com/networknt/light-rest-4j/issues/5)
- Upgrade dependencies to the latest version [\#4](https://github.com/networknt/light-rest-4j/issues/4)

## [1.2.7](https://github.com/networknt/light-rest-4j/tree/1.2.7) (2017-03-28)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.2.6...1.2.7)

**Closed issues:**

- Upgrade undertow to 1.4.11.Final [\#3](https://github.com/networknt/light-rest-4j/issues/3)

## [1.2.6](https://github.com/networknt/light-rest-4j/tree/1.2.6) (2017-03-18)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.2.5...1.2.6)

**Implemented enhancements:**

- Token scope and spec scope mismatch error is not clear in logs [\#2](https://github.com/networknt/light-rest-4j/issues/2)

## [1.2.5](https://github.com/networknt/light-rest-4j/tree/1.2.5) (2017-03-04)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.2.4...1.2.5)

## [1.2.4](https://github.com/networknt/light-rest-4j/tree/1.2.4) (2017-02-20)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.2.3...1.2.4)

## [1.2.3](https://github.com/networknt/light-rest-4j/tree/1.2.3) (2017-02-09)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.2.2...1.2.3)

## [1.2.2](https://github.com/networknt/light-rest-4j/tree/1.2.2) (2017-02-04)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.2.1...1.2.2)

## [1.2.1](https://github.com/networknt/light-rest-4j/tree/1.2.1) (2017-01-25)
[Full Changelog](https://github.com/networknt/light-rest-4j/compare/1.2.0...1.2.1)

## [1.2.0](https://github.com/networknt/light-rest-4j/tree/1.2.0) (2017-01-22)
**Closed issues:**

- Move swagger, security and validator handlers from light-java [\#1](https://github.com/networknt/light-rest-4j/issues/1)



\* *This Change Log was automatically generated by [github_changelog_generator](https://github.com/skywinder/Github-Changelog-Generator)*
