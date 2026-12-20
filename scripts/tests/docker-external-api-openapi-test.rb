#!/usr/bin/env ruby
# frozen_string_literal: true

require 'set'
require 'yaml'
require 'date'
require 'json'
require 'digest'

# 讀取 nginx.conf／SecurityConfig.java 等含中文註解的檔案時，不能依賴呼叫端 shell 的
# locale（LANG/LC_ALL 未設定時 Ruby 預設 external encoding 為 US-ASCII，讀到中文字元
# 即丟 ArgumentError），一律固定為 UTF-8。
Encoding.default_external = Encoding::UTF_8
Encoding.default_internal = Encoding::UTF_8

ROOT = File.expand_path('../..', __dir__)
NGINX = File.join(ROOT, 'api-gateway/nginx.conf')
FRONTEND_NGINX = File.join(ROOT, 'frontend/nginx.conf')
FRONTEND_NGINX_APP = File.join(ROOT, 'frontend/nginx-app.conf')
BFF_SECURITY = File.join(ROOT, 'bff/src/main/java/com/steven/assets/bff/config/SecurityConfig.java')
OPENAPI = File.join(ROOT, 'docs/openapi/docker-external-api.yaml')
COMPOSE = File.join(ROOT, 'docker-compose.yml')
HTTP_METHODS = %w[get put post delete options head patch trace].freeze
WEAK_DESCRIPTION = /\A(?:`?[A-Za-z0-9_.-]+`?\s*)?(?:資料|欄位|物件|陣列|schema)\.?\z/i
LEGACY_DESCRIPTION_FALLBACK = '型別、可空性與限制以本 OpenAPI schema 為準。'
TASK497_SCHEMA_PREFIX = /\Acomponents\.schemas\.(?:SrppProjection|SrppOrderPlan|SrppSymbolRuleFact)/

MANIFEST = {
  ['GET', '/api/quotes'] => %w[200 400 502 504],
  ['GET', '/api/quotes/one'] => %w[200 204 400 502 504],
  ['GET', '/api/public/market-index'] => %w[200 400 500 502 504],
  ['GET', '/api/assets/latest'] => %w[200 400 404 500 502 503 504],
  ['GET', '/api/public/exchange-rate/usd-twd'] => %w[200 404 502 504],
  ['POST', '/api/public/crawler-data/rescan'] => %w[200 405 502 503 504],
  ['GET', '/api/public/market-analysis/today'] => %w[200 502 503 504],
  ['GET', '/api/public/portfolio-advice/latest'] => %w[200 400 502 503 504],
  ['GET', '/api/public/trading-radar/today'] => %w[200 400 502 503 504],
  ['GET', '/api/public/trading-radar/stock'] => %w[200 400 404 502 503 504],
  ['GET', '/api/public/trading-radar/details'] => %w[200 400 404 405 502 503 504],
  ['GET', '/api/public/transactions'] => %w[200 400 502 503 504],
  ['GET', '/api/public/trading-calendar'] => %w[200 400 502 503 504],
  ['GET', '/api/public/commodity-prices'] => %w[200 400 405 502 503 504],
  ['GET', '/api/public/srpp/daily-context'] => %w[200 400 404 405 409 500 502 503 504],
  ['GET', '/api/public/srpp/calculation-context'] => %w[200 400 404 405 409 500 502 503 504],
  ['GET', '/api/public/srpp/calculations'] => %w[200 400 404 405 409 500 502 503 504],
  ['GET', '/api/public/srpp/market-facts'] => %w[200 400 404 405 409 500 502 503 504],
  ['GET', '/api/public/srpp/completed-technicals'] => %w[200 400 405 502 504],
  ['GET', '/api/public/srpp/technical-series'] => %w[200 400 405 502 504],
  ['GET', '/api/public/srpp/us-report-calculations'] => %w[200 400 404 405 409 500 502 503 504],
  ['GET', '/api/public/srpp/report-calculations'] => %w[200 400 404 405 409 502 503 504],
  ['GET', '/api/public/srpp/order-plan'] => %w[200 400 404 405 409 502 503 504],
  ['GET', '/api/public/srpp/symbol-rule-facts'] => %w[200 400 404 405 409 502 503 504],
  ['POST', '/api/srpp/investment-reports'] => %w[200 400 401 405 409 413 415 502 504],
  ['POST', '/api/srpp/daily-report-mail'] => %w[200 400 401 409 413 502 503],
  ['GET', '/api/srpp/daily-report-mail/{idempotencyKey}'] => %w[200 400 401 404 409 502],
  ['POST', '/api/public/srpp/event-evidence/capture'] => %w[200 201 400 409 415 422 500 502 503],
  ['POST', '/api/public/srpp/daily-decision/evaluate'] => %w[200 201 202 400 409 415 500 502 503]
}.transform_values(&:to_set).freeze

OPERATION_IDS = {
  ['GET', '/api/quotes'] => 'listLatestQuotes',
  ['GET', '/api/quotes/one'] => 'getLatestQuote',
  ['GET', '/api/public/market-index'] => 'getPublicMarketIndex',
  ['GET', '/api/assets/latest'] => 'getLatestAssets',
  ['GET', '/api/public/exchange-rate/usd-twd'] => 'getPublicUsdTwd',
  ['POST', '/api/public/crawler-data/rescan'] => 'triggerPublicCrawlerRescan',
  ['GET', '/api/public/market-analysis/today'] => 'getPublicMarketAnalysisToday',
  ['GET', '/api/public/portfolio-advice/latest'] => 'getPublicPortfolioAdviceLatest',
  ['GET', '/api/public/trading-radar/today'] => 'getPublicTradingRadarTodayList',
  ['GET', '/api/public/trading-radar/stock'] => 'getPublicTradingRadarStockDetail',
  ['GET', '/api/public/trading-radar/details'] => 'getPublicTradingRadarDetails',
  ['GET', '/api/public/transactions'] => 'getPublicTransactionHistory',
  ['GET', '/api/public/trading-calendar'] => 'getPublicTradingCalendar',
  ['GET', '/api/public/commodity-prices'] => 'getPublicCommodityPrices',
  ['GET', '/api/public/srpp/daily-context'] => 'getSrppDailyContext',
  ['GET', '/api/public/srpp/calculation-context'] => 'getSrppCalculationContext',
  ['GET', '/api/public/srpp/calculations'] => 'getSrppCalculations',
  ['GET', '/api/public/srpp/market-facts'] => 'getSrppMarketFacts',
  ['GET', '/api/public/srpp/completed-technicals'] => 'getSrppCompletedTechnicals',
  ['GET', '/api/public/srpp/technical-series'] => 'getSrppTechnicalSeries',
  ['GET', '/api/public/srpp/us-report-calculations'] => 'getSrppUsReportCalculations',
  ['GET', '/api/public/srpp/report-calculations'] => 'getSrppReportCalculations',
  ['GET', '/api/public/srpp/order-plan'] => 'getSrppOrderPlan',
  ['GET', '/api/public/srpp/symbol-rule-facts'] => 'getSrppSymbolRuleFacts',
  ['POST', '/api/srpp/investment-reports'] => 'archiveSrppInvestmentReport',
  ['POST', '/api/srpp/daily-report-mail'] => 'sendSrppDailyReportMail',
  ['GET', '/api/srpp/daily-report-mail/{idempotencyKey}'] => 'getSrppDailyReportMail',
  ['POST', '/api/public/srpp/event-evidence/capture'] => 'captureSrppEventEvidence',
  ['POST', '/api/public/srpp/daily-decision/evaluate'] => 'evaluateSrppDailyDecision'
}.freeze

def assert!(condition, message)
  raise message unless condition
end

# Keep Task497's synthetic sealed examples honest with the same RFC-8785 subset as SrppJcs:
# sorted object members, compact UTF-8 JSON, integer numbers only, and ordinary JSON scalars.
def task497_jcs(value)
  case value
  when Hash
    '{' + value.keys.sort.map { |key| JSON.generate(key) + ':' + task497_jcs(value.fetch(key)) }.join(',') + '}'
  when Array
    '[' + value.map { |item| task497_jcs(item) }.join(',') + ']'
  when String
    JSON.generate(value)
  when Integer
    value.to_s
  when TrueClass
    'true'
  when FalseClass
    'false'
  when NilClass
    'null'
  else
    raise "Task497 example contains unsupported JCS value: #{value.class}"
  end
end

def nginx_routes
  config = File.read(NGINX)
  # Only the verified loopback server is excluded. A /healthz on 9090 must still fail parity.
  servers = config.scan(/^    server \{\n.*?^    \}$/m)
  assert!(servers.length == 2 && config.scan(/^\s*listen\s+([^;]+);/).flatten.sort ==
          ['127.0.0.1:9091', '9090'], '只允許原 9090 與容器 loopback 9091')
  probe = servers.find { |server| server.include?('listen 127.0.0.1:9091;') }
  assert!(probe && probe.scan(/^\s*location\s+([^{]+) \{/).flatten == ['= /healthz', '/'] &&
          probe.include?('resolver 127.0.0.11 valid=10s ipv6=off;') &&
          probe.include?('if ($request_method != GET) { return 405; }') &&
          probe.include?('set $health_upstream bff:8080;') &&
          probe.scan(/proxy_pass [^;]+;/) == ['proxy_pass http://$health_upstream/actuator/health;'] &&
          probe.match?(%r{location / \{\s*return 404;\s*\}}), '探針僅能以 GET 代理 BFF 健康狀態')
  public_config = config.sub(probe, '')
  assert!(!public_config.include?('/healthz') && !public_config.include?('/actuator/health'),
          '9090 不得提供內部探針')
  lines = public_config.lines(chomp: true)
  routes = {}
  lines.each_with_index do |line, index|
    match = line.match(/^(\s*)location = (\/\S+) \{\s*$/)
    next unless match

    indent = match[1].length
    path = match[2]
    body = []
    cursor = index + 1
    while cursor < lines.length && lines[cursor] !~ /^\s{#{indent}}\}\s*$/
      body << lines[cursor]
      cursor += 1
    end
    guards = body.map { |entry| entry[/if \(\$request_method != ([A-Z]+)\)/, 1] }.compact.uniq
    assert!(guards.length == 1, "#{path}: exact location 必須只有一個 method guard")
    assert!(!routes.key?(path), "#{path}: api-gateway exact location 重複")
    routes[path] = guards.first
  end
  assert!(public_config.scan(/^\s*location\s+=/).length == routes.length, '9090 有未解析的 exact 路徑')
  # This route has a validated path variable, therefore nginx needs a bounded regex rather than
  # a literal location. Normalize only this known regex into the OpenAPI template path.
  regex_index = lines.index { |line| line.match?(%r{location ~ "?\^/api/srpp/daily-report-mail/}) }
  if regex_index
    body = []
    cursor = regex_index + 1
    while cursor < lines.length && lines[cursor] !~ /^\s{8}\}\s*$/
      body << lines[cursor]
      cursor += 1
    end
    guards = body.map { |entry| entry[/if \(\$request_method != ([A-Z]+)\)/, 1] }.compact.uniq
    assert!(guards == ['GET'], 'SRPP mail key route 必須只有 GET method guard')
    routes['/api/srpp/daily-report-mail/{idempotencyKey}'] = 'GET'
  end
  routes
end

def resolve_ref(document, ref)
  assert!(ref.is_a?(String) && ref.start_with?('#/'), "只允許 local $ref：#{ref.inspect}")
  ref.delete_prefix('#/').split('/').reduce(document) do |node, token|
    key = token.gsub('~1', '/').gsub('~0', '~')
    assert!(node.is_a?(Hash) && node.key?(key), "無法解析 $ref #{ref}（缺 #{key}）")
    node[key]
  end
end

def walk(value, &block)
  yield value
  case value
  when Hash
    value.each_value { |child| walk(child, &block) }
  when Array
    value.each { |child| walk(child, &block) }
  end
end

def concrete_description!(node, path, kind)
  description = node.is_a?(Hash) ? node['description'].to_s.strip : ''
  assert!(!description.empty?, "#{kind} #{path}: 缺 YAML concrete description")
  assert!(description != LEGACY_DESCRIPTION_FALLBACK,
          "#{kind} #{path}: 不可使用 renderer fallback")
  assert!(!description.match?(WEAK_DESCRIPTION),
          "#{kind} #{path}: description 不可只是名稱重述或泛稱")
  description
end

def assert_enum_values_documented!(node, description, path)
  values = node['enum'] || (node.key?('const') ? [node['const']] : [])
  values.each do |value|
    literal = value.nil? ? 'null' : value.to_s
    assert!(description.include?(literal),
            "enum #{path}: description 必須解釋值 #{literal.inspect}")
  end
end

def schema_references(value, references = [])
  case value
  when Hash
    ref = value['$ref']
    references << ref if ref.is_a?(String) && ref.start_with?('#/components/schemas/')
    value.each_value { |child| schema_references(child, references) }
  when Array
    value.each { |child| schema_references(child, references) }
  end
  references
end

def reachable_schema_names(document)
  schemas = document.dig('components', 'schemas')

  names = {}
  pending = schema_references(document.fetch('paths')).map { |ref| ref.delete_prefix('#/components/schemas/') }
  until pending.empty?
    name = pending.shift
    next if names[name]

    schema = schemas.fetch(name) { raise "paths 引用了不存在的 schema #{name}" }
    names[name] = true
    pending.concat(schema_references(schema).map { |ref| ref.delete_prefix('#/components/schemas/') })
  end
  names.keys
end

def assert_schema_descriptions!(node, path, kind: 'schema')
  return unless node.is_a?(Hash)

  # Task497's compact inline leaf definitions are mechanically audited below for closed shape,
  # enums, nullability and cardinality.  The parent component still has concrete prose, while a
  # duplicated sentence on every scalar would obscure the generated Swagger table.
  return if path.match?(TASK497_SCHEMA_PREFIX) && !node.key?('description')

  description = concrete_description!(node, path, kind)
  assert_enum_values_documented!(node, description, path)
  node.fetch('properties', {}).each do |property, definition|
    assert_schema_descriptions!(definition, "#{path}.#{property}", kind: 'property')
  end
  assert_schema_descriptions!(node['items'], "#{path}[]", kind: 'array item') if node['items'].is_a?(Hash)
  if node['additionalProperties'].is_a?(Hash)
    assert_schema_descriptions!(node['additionalProperties'], "#{path}{*}", kind: 'map value')
  end
  %w[allOf anyOf oneOf].each do |composition|
    Array(node[composition]).each_with_index do |variant, index|
      assert_schema_descriptions!(variant, "#{path}.#{composition}[#{index}]", kind: 'variant')
    end
  end
end

document = YAML.safe_load(File.read(OPENAPI), aliases: false)
compose = YAML.safe_load(File.read(COMPOSE), aliases: false)
assert!(document.fetch('openapi').to_s.match?(/\A3\./), 'OpenAPI 版本必須是 3.x')
assert!(document.dig('info', 'version') == '1.34.0', 'Task 686 OpenAPI info.version 必須為 1.34.0')
assert!(document['security'] == [], 'OpenAPI global security 必須明確為空陣列')

server_urls = document.fetch('servers').map { |server| server.fetch('url') }
assert!(server_urls.include?('http://127.0.0.1:9090'), '缺 loopback 9090 server')
assert!(server_urls.any? { |url| url.match?(%r{\Ahttps://[^/]+\.ts\.net:9090\z}) },
        '缺 Tailscale 私網 HTTPS :9090 server')
assert!(server_urls.length == 2, 'servers 只能列 loopback 與 Tailscale 私網')

gateway_healthcheck = compose.dig('services', 'api-gateway', 'healthcheck', 'test')
expected_gateway_healthcheck = [
  'CMD-SHELL',
  'wget -qO- http://127.0.0.1:9091/healthz >/dev/null || exit 1'
]
assert!(gateway_healthcheck == expected_gateway_healthcheck &&
        compose.dig('services', 'api-gateway', 'healthcheck', 'interval') == '10s',
        'api-gateway 每十秒只探測容器內部 /healthz')
assert!(compose.dig('services', 'api-gateway', 'ports') == ['127.0.0.1:9090:9090'],
        'api-gateway 不得發布探針埠')

paths = document.fetch('paths')
openapi_routes = {}
operation_ids = []
paths.each do |path, path_item|
  path_item.each do |method, operation|
    next unless HTTP_METHODS.include?(method)

    key = [method.upcase, path]
    assert!(!openapi_routes.key?(key), "OpenAPI operation 重複：#{key.join(' ')}")
    openapi_routes[key] = operation
    operation_id = operation['operationId']
    assert!(!operation_id.to_s.empty?, "#{key.join(' ')} 缺 operationId")
    tags = operation['tags']
    assert!(tags.is_a?(Array) && !tags.empty? && tags.all? { |tag| !tag.to_s.strip.empty? },
            "#{key.join(' ')} tags 必須是非空陣列且不得含空值")
    assert!(!operation['summary'].to_s.strip.empty?, "#{key.join(' ')} 缺 nonempty summary")
    concrete_description!(operation, key.join(' '), 'operation')
    operation_ids << operation_id
  end
end
assert!(operation_ids.uniq.length == operation_ids.length, 'operationId 必須全部唯一')
assert!(openapi_routes.transform_values { |operation| operation.fetch('operationId') } == OPERATION_IDS,
        '二十九路 operationId 必須與 9090 manifest 完全一致')

gateway_set = nginx_routes.map { |path, method| [method, path] }.to_set
openapi_set = openapi_routes.keys.to_set
observation_pair = ["POST", "/api/srpp/ai-flow/events"]
assert!(gateway_set == MANIFEST.keys.to_set | Set[observation_pair],
        "api-gateway allowlist 與金融29+觀測1 union manifest 不同\ngateway=#{gateway_set.to_a.sort}\nmanifest=#{MANIFEST.keys.sort}")
assert!(openapi_set == MANIFEST.keys.to_set,
        "OpenAPI paths 與二十九路 manifest 不同\nopenapi=#{openapi_set.to_a.sort}\nmanifest=#{MANIFEST.keys.sort}")

walk(document) do |node|
  resolve_ref(document, node['$ref']) if node.is_a?(Hash) && node.key?('$ref')
end

# RFC ProblemDetail / Spring default errors 允許擴充欄位；`LatestQuoteShared` 是唯一由 outer
# unevaluatedProperties 關閉的 allOf base，不能自行 additionalProperties:false，否則 Detailed 會
# 在 shared 子 schema 就拒絕它的合法 Fubon additions。其餘固定 object 必須關閉
# additionalProperties，真正的 map 則必須以 typed schema 描述 value。
dynamic_objects = Set['ProblemDetail', 'SpringBasicError', 'SpringWebFluxBasicError', 'SrppDailyReportMailRequest']
outer_closed_composition_bases = Set['LatestQuoteShared']
document.dig('components', 'schemas').each do |name, schema|
  next unless schema.is_a?(Hash) && schema['type'] == 'object'

  additional = schema['additionalProperties']
  if dynamic_objects.include?(name)
    assert!(additional == true, "#{name}: 擴充型 error schema 應明確允許 extension members")
  elsif outer_closed_composition_bases.include?(name)
    assert!(!schema.key?('additionalProperties'),
            "#{name}: allOf base 不可自行 additionalProperties:false，必須由 outer unevaluatedProperties 關閉")
  elsif schema.key?('properties')
    assert!(additional == false, "#{name}: 固定 object 必須 additionalProperties: false")
  else
    assert!(additional.is_a?(Hash) && !additional.empty?, "#{name}: map value schema 不可未型別化")
  end
end

openapi_routes.each do |key, operation|
  method, path = key
  parameters = operation.fetch('parameters', [])
  parameters.each do |parameter|
    %w[name in required description schema].each do |field|
      assert!(parameter.key?(field), "#{method} #{path}: parameter 缺 #{field}")
    end
    assert!([true, false].include?(parameter['required']),
            "#{method} #{path}: parameter required 必須是 boolean")
    assert!(parameter['schema'].is_a?(Hash), "#{method} #{path}: parameter schema 不完整")
    parameter_description = concrete_description!(parameter, "#{method} #{path}.#{parameter['name']}", 'parameter')
    assert_enum_values_documented!(parameter['schema'], parameter_description,
                                   "#{method} #{path}.#{parameter['name']}")
    assert!(parameter.key?('example'), "#{method} #{path}: parameter 缺合成 example")
  end

  if operation.key?('requestBody')
    body = operation.fetch('requestBody')
    assert!(body.key?('required') && body['content'].is_a?(Hash) && !body['content'].empty?,
            "#{method} #{path}: requestBody 不完整")
    body['content'].each do |media_type, media|
      assert!(media['schema'].is_a?(Hash), "#{method} #{path}: #{media_type} requestBody 缺 schema")
      assert!(media.key?('example') || media.key?('examples'),
              "#{method} #{path}: #{media_type} requestBody 缺 example")
    end
  end

  responses = operation.fetch('responses')
  assert!(responses.keys.to_set == MANIFEST.fetch(key),
          "#{method} #{path}: response status 漂移：#{responses.keys.sort} != #{MANIFEST.fetch(key).to_a.sort}")
  responses.each do |status, raw_response|
    response = raw_response.key?('$ref') ? resolve_ref(document, raw_response.fetch('$ref')) : raw_response
    concrete_description!(response, "#{method} #{path}.responses.#{status}", 'response')
    if key == ['GET', '/api/quotes/one'] && status == '204'
      assert!(!response.key?('content'), 'GET /api/quotes/one 204 不可宣告 body')
      next
    end
    content = response['content']
    assert!(content.is_a?(Hash) && !content.empty?, "#{method} #{path} #{status}: 缺 response body content")
    if status.start_with?('2')
      assert!(content.key?('application/json'),
              "#{method} #{path} #{status}: 有 body 的成功 response 必須含 application/json")
    end
    content.each do |media_type, media|
      assert!(media['schema'].is_a?(Hash), "#{method} #{path} #{status} #{media_type}: 缺 schema")
      next unless status.start_with?('2')

      assert!(media.key?('example') || media.key?('examples'),
              "#{method} #{path} #{status} #{media_type}: 成功 body 缺直接合成 example")
    end
  end
end

radar_success_schema = openapi_routes
                       .fetch(['GET', '/api/public/trading-radar/today'])
                       .dig('responses', '200', 'content', 'application/json', 'schema')
assert!(radar_success_schema == {'$ref' => '#/components/schemas/TradingRadarListResponse'},
        '交易雷達 list 200 application/json 必須精確引用 TradingRadarListResponse')
radar_stock = openapi_routes.fetch(['GET', '/api/public/trading-radar/stock'])
assert!(radar_stock.fetch('parameters').map { |parameter| parameter.fetch('name') } == %w[stockCode market email],
        '交易雷達 detail 只能含 stockCode/market exact selector 與 Requirement 140 的可選 email')
assert!(radar_stock.dig('responses', '200', 'content', 'application/json', 'schema') ==
          {'$ref' => '#/components/schemas/TradingRadarStockDetailResponse'},
        '交易雷達 detail 200 必須精確引用 TradingRadarStockDetailResponse')
batch = openapi_routes.fetch(['GET', '/api/public/trading-radar/details'])
market, codes, email = batch.fetch('parameters')
assert!(!batch.key?('requestBody') && [market, codes, email].all? { |param| param['in'] == 'query' } &&
        market['required'] && market.dig('schema', 'const') == '台股' && codes['required'] && !email['required'],
        '台股批次只接受指定市場、單一代號清單與選填 email')
assert!(codes.fetch('schema') == {
  'type' => 'string', 'minLength' => 1, 'maxLength' => 519,
  'pattern' => '^[A-Za-z0-9.-]{1,12}(?:,[A-Za-z0-9.-]{1,12}){0,39}$'
} && codes.fetch('description').include?('相異代號'), '台股批次須明列 1 到 40 個相異代號')
batch_responses = batch.fetch('responses')
batch_json = batch_responses.dig('200', 'content', 'application/json')
assert!(batch_json.fetch('schema') == {
  'type' => 'array', 'minItems' => 1, 'maxItems' => 40, 'uniqueItems' => true,
  'items' => radar_stock.dig('responses', '200', 'content', 'application/json', 'schema')
}, '台股批次須回傳與單檔相同的完整明細陣列')
assert!(batch_json.dig('examples', 'synthetic', 'value').map { |row| row.dig('stock', 'stockCode') } ==
        codes.fetch('example').split(','), '明細範例的代號、順序和請求須一致')
assert!(batch_responses.values.all? { |resp| resp.dig('headers', 'Cache-Control', 'schema', 'const') == 'private, no-store' } &&
        batch_responses.dig('405', 'headers', 'Allow', 'schema', 'const') == 'GET',
        '台股批次須禁止快取且只允許 GET')
transactions = openapi_routes.fetch(['GET', '/api/public/transactions'])
assert!(transactions.fetch('parameters').map { |parameter| parameter.fetch('name') } == %w[year start end email],
        'transactions 只能含 year/start/end strict filter 與 Requirement 140 的可選 email')
assert!(transactions.dig('responses', '200', 'content', 'application/json', 'schema') ==
          {'$ref' => '#/components/schemas/PublicTransactionHistoryResponse'},
        'transactions 200 必須精確引用 PublicTransactionHistoryResponse')

# Requirement 140 的 owner-scoped public API 都必須用相同的 synthetic email parameter，並把
# email lookup failure 與下游 current-read failure 的契約清楚分開。這些是安全契約，不能只靠
# renderer 產出 Markdown 後目視檢查。
personal_owner_operations = {
  ['GET', '/api/assets/latest'] => %w[email],
  ['GET', '/api/public/portfolio-advice/latest'] => %w[email],
  ['GET', '/api/public/trading-radar/today'] => %w[email],
  ['GET', '/api/public/trading-radar/stock'] => %w[stockCode market email],
  ['GET', '/api/public/trading-radar/details'] => %w[market stockCodes email],
  ['GET', '/api/public/transactions'] => %w[year start end email],
  ['GET', '/api/public/srpp/daily-context'] => %w[tradingDate slot policyBundleSha256 email view packageId sourceId],
  ['GET', '/api/public/srpp/calculation-context'] => %w[tradingDate slot policyBundleSha256 email],
  ['GET', '/api/public/srpp/calculations'] => %w[contextId calculationIds stockCodes email],
  ['GET', '/api/public/srpp/market-facts'] => %w[contextId stockCodes include email]
}.freeze
personal_owner_operations.each do |key, expected_parameters|
  operation = openapi_routes.fetch(key)
  assert!(operation.fetch('parameters').map { |parameter| parameter.fetch('name') } == expected_parameters,
          "#{key.join(' ')}: Requirement 140 parameter 順序或集合漂移")
  email = operation.fetch('parameters').find { |parameter| parameter.fetch('name') == 'email' }
  assert!(email.dig('schema', 'type') == 'string' && email.dig('schema', 'format') == 'email' &&
          email.dig('schema', 'maxLength') == 254,
          "#{key.join(' ')}: email 必須是 maxLength 254 的 email string")
  assert!(email.fetch('example') == 'selected@example.invalid',
          "#{key.join(' ')}: email example 必須是 synthetic fixture")
  assert!(email.fetch('description').include?('格式不合法回 400') &&
          email.fetch('description').include?('查無帳號或帳號非 ACTIVE 回 503'),
          "#{key.join(' ')}: email parameter 必須說明 400 與 anti-enumeration 503 契約")
end

latest_assets = openapi_routes.fetch(['GET', '/api/assets/latest'])
latest_assets_400 = latest_assets.dig('responses', '400', 'content', 'application/problem+json', 'example')
assert!(latest_assets_400.fetch('detail') == 'email 格式不合法',
        'latest assets email invalid 必須回精確 detail')
assert!(latest_assets.dig('responses', '503', 'content', 'application/problem+json', 'examples',
                          'emailLookupUnavailable', 'value', 'detail') == '指定帳號不可用',
        'latest assets email lookup failure 必須有 canonical 503 example')

portfolio_advice = openapi_routes.fetch(['GET', '/api/public/portfolio-advice/latest'])
portfolio_400 = portfolio_advice.dig('responses', '400', 'content', 'application/problem+json', 'example')
assert!(portfolio_400.fetch('detail') == 'email 格式不合法',
        'portfolio advice email invalid 必須回精確 detail')
assert!(!portfolio_advice.dig('responses', '502', 'description').include?('bootstrap lookup'),
        'portfolio advice by-email lookup failure 不得文件化為 502')
assert!(portfolio_advice.dig('responses', '503', 'content', 'application/problem+json', 'examples',
                             'emailLookupUnavailable', 'value', 'detail') == '指定帳號不可用',
        'portfolio advice email lookup failure 必須有 canonical 503 example')

radar_today = openapi_routes.fetch(['GET', '/api/public/trading-radar/today'])
radar_today_400 = radar_today.dig('responses', '400', 'content', 'application/problem+json', 'example')
assert!(radar_today_400.fetch('detail') == 'email 格式不合法',
        'trading radar today email invalid 必須回精確 detail')
radar_stock_400 = radar_stock.dig('responses', '400', 'content', 'application/problem+json', 'examples')
assert!(radar_stock_400.dig('invalidEmail', 'value', 'detail') == 'email 格式不合法' &&
        radar_stock_400.dig('invalidSelector', 'value', 'detail') == '股票代號或市場別格式不合法' &&
        radar_stock.dig('description').include?('email` 格式驗證優先'),
        'trading radar stock 必須同時保留 email 優先與 selector 400 契約')

transactions_400 = transactions.dig('responses', '400', 'content', 'application/problem+json', 'examples')
assert!(transactions_400.dig('invalidEmail', 'value', 'detail') == 'email 格式不合法' &&
        transactions_400.dig('invalidFilter', 'value', 'detail') == '交易紀錄篩選條件不合法' &&
        transactions.dig('description').include?('email 格式驗證優先於 filter'),
        'transactions 必須同時保留 email 優先與 filter 400 契約')

calendar = openapi_routes.fetch(['GET', '/api/public/trading-calendar'])
assert!(calendar.fetch('parameters').map { |parameter| parameter.fetch('name') } == ['year'],
        'trading-calendar 必須只含 year')
assert!(calendar.dig('responses', '200', 'content', 'application/json', 'schema') ==
          {'$ref' => '#/components/schemas/PublicTradingCalendarResponse'},
        'trading-calendar 200 必須精確引用 PublicTradingCalendarResponse')

commodity = openapi_routes.fetch(['GET', '/api/public/commodity-prices'])
assert!(commodity.fetch('parameters', []).empty? && !commodity.key?('requestBody'),
        'commodity-prices 不可宣告 query parameter 或 request body')
assert!(commodity.dig('responses', '200', 'content', 'application/json', 'schema') ==
          {'$ref' => '#/components/schemas/CommodityPriceBatchResponse'},
        'commodity-prices 200 必須精確引用固定 CommodityPriceBatchResponse')
assert!(commodity.dig('responses', '405', 'headers', 'Allow', 'schema') ==
          {'type' => 'string', 'const' => 'GET'},
        'commodity-prices 非 GET 必須由 gateway 回 Allow: GET')
%w[502 504].each do |status|
  content = commodity.dig('responses', status, 'content')
  assert!(content.keys.to_set == Set['application/problem+json', 'text/html'],
          "commodity-prices #{status} 必須同時文件化 BFF ProblemDetail 與 Nginx HTML alternative")
end
assert!(commodity.dig('responses', '503', 'content').keys == ['application/problem+json'],
        'commodity-prices 503 只可為 BFF transport ProblemDetail')

schemas = document.dig('components', 'schemas')
v2_fixture = File.read(File.join(ROOT, 'spec/fixtures/srpp_formula_manifest_v2.json')).strip
assert!(Digest::SHA256.hexdigest(v2_fixture) == '0f3d9b67dcb7d519f8ef5e9ee378d86eaf26228409199bc487036732e0186e86',
        'Task 476 V2 manifest fixture digest 漂移')
assert!(document.dig('components', 'examples', 'SrppFormulaManifestV2', 'value') == JSON.parse(v2_fixture),
        'OpenAPI V2 manifest 例子必須與唯一 fixture 相同')
unknown_interest = schemas.dig('SrppDepositGroup', 'properties', 'estimatedAnnualInterest', 'example')
assert!(unknown_interest == {'value' => nil, 'unit' => 'TWD', 'quality' => 'UNAVAILABLE',
                             'reasonCodes' => ['DEPOSIT_INTEREST_RATE_UNKNOWN'], 'sourceIds' => []},
        'OpenAPI V2 未知利率合成例必須維持五欄 SrppMetric')

completed = openapi_routes.fetch(['GET', '/api/public/srpp/completed-technicals'])
assert!(completed.fetch('parameters').map { |parameter| parameter.fetch('name') } ==
        %w[market asOf stockCodes], 'completed-technicals 必須固定三個必填參數')
assert!(completed.dig('responses', '200', 'content', 'application/json', 'schema') ==
        {'$ref' => '#/components/schemas/SrppCompletedTechnicalsResponse'},
        'completed-technicals 200 必須使用嚴格 schema')
assert!(completed.dig('responses', '200', 'headers', 'Cache-Control', 'schema') ==
        {'type' => 'string', 'const' => 'private, no-store'},
        'completed-technicals success 必須 no-store')

series = openapi_routes.fetch(['GET', '/api/public/srpp/technical-series'])
assert!(series.fetch('parameters').map { |parameter| parameter.fetch('name') } ==
        %w[market stockCode asOf bars], 'technical-series 必須固定四個參數')
assert!(series.dig('responses', '200', 'content', 'application/json', 'schema') ==
        {'$ref' => '#/components/schemas/SrppTechnicalSeriesResponse'},
        'technical-series 200 必須使用嚴格 schema')
assert!(series.dig('responses', '200', 'headers', 'Cache-Control', 'schema') ==
        {'type' => 'string', 'const' => 'private, no-store'},
        'technical-series success 必須 no-store')

# Task 467: the three on-demand SRPP paths use strict exact parameters and their own response schemas.
{
  ['GET', '/api/public/srpp/calculation-context'] => ['SrppCalculationContextResponse', %w[tradingDate slot policyBundleSha256 email]],
  ['GET', '/api/public/srpp/calculations'] => ['SrppCalculationsResponse', %w[contextId calculationIds stockCodes email]],
  ['GET', '/api/public/srpp/market-facts'] => ['SrppMarketFactsResponse', %w[contextId stockCodes include email]]
}.each do |key, (schema_name, parameter_names)|
  operation = openapi_routes.fetch(key)
  assert!(operation.fetch('parameters').map { |parameter| parameter.fetch('name') } == parameter_names,
          "#{key.join(' ')} query parameter 順序或集合漂移")
  assert!(operation.dig('responses', '200', 'headers', 'Cache-Control', 'schema') ==
          {'type' => 'string', 'const' => 'private, no-store'},
          "#{key.join(' ')} success 必須 no-store")
  assert!(operation.dig('responses', '200', 'content', 'application/json', 'schema') ==
          {'$ref' => "#/components/schemas/#{schema_name}"},
          "#{key.join(' ')} success schema 漂移")
  assert!(operation.dig('responses', '405', 'headers', 'Allow', 'schema') ==
          {'type' => 'string', 'const' => 'GET'},
          "#{key.join(' ')} 必須只允許 GET")
  assert!(operation.dig('responses', '504') == {'$ref' => '#/components/responses/NginxGatewayTimeout'},
          "#{key.join(' ')} 504 必須引用共用 gateway response")
end
assert!(schemas.fetch('SrppOrchestratedProblem').dig('properties', 'instance', 'enum') == [
  '/api/public/srpp/calculation-context', '/api/public/srpp/calculations', '/api/public/srpp/market-facts'
], '按需 SRPP RFC 9457 problem 只能出現在三條新路由')
assert!(document.dig('components', 'responses', 'SrppOrchestratedProblem', 'content',
                     'application/problem+json', 'schema') ==
        {'$ref' => '#/components/schemas/SrppOrchestratedProblem'},
        '新按需 SRPP error response 必須使用專用 problem schema')
coverage_fields = %w[status requestedCount successCount partialCount unavailableCount]
%w[SrppCalculationsResponse SrppMarketFactsResponse].each do |name|
  coverage = schemas.fetch(name).dig('properties', 'coverage')
  assert!(coverage.is_a?(Hash) && coverage['type'] == 'object' && coverage['additionalProperties'] == false,
          "#{name}.coverage 必須是 strict object")
  assert!(coverage.dig('required') == coverage_fields,
          "#{name}.coverage 必須要求 status 與四種 query-subset 計數")
  assert!(coverage_fields.all? { |field| coverage.dig('properties', field).is_a?(Hash) },
          "#{name}.coverage 欄位 schema 缺漏")
end
symbol_fact = schemas.fetch('SrppSymbolMarketFact')
assert!(symbol_fact['additionalProperties'] == false && symbol_fact.dig('required').include?('status'),
        '每個 market-facts symbol 必須有 strict overall status')
assert!(symbol_fact.dig('properties', 'status', 'enum') == %w[COMPLETE PARTIAL UNAVAILABLE],
        'market-facts symbol status enum 漂移')
assert!(openapi_routes.fetch(['GET', '/api/public/srpp/market-facts']).dig('description').include?('不 refresh') &&
        openapi_routes.fetch(['GET', '/api/public/srpp/market-facts']).dig('description').include?('來源 revision'),
        'market-facts 必須文件化呼叫時讀取既存 cache 且固定獨立 market revision')

# Requirement 163／Task 454：SRPP 共用計算結果。YAML 1.1 會把未加引號的 09:05 解析成整數 32700，
# 因此 slot parameter 與 SrppContext.slot 的 enum 必須精確為字串陣列。
srpp = openapi_routes.fetch(['GET', '/api/public/srpp/daily-context'])
srpp_parameters = srpp.fetch('parameters').to_h { |parameter| [parameter.fetch('name'), parameter] }
assert!(srpp_parameters.fetch('slot').dig('schema', 'enum') == ['09:05', '11:40'],
        'SRPP slot parameter enum 必須是字串 09:05／11:40')
assert!(schemas.dig('SrppContext', 'properties', 'slot', 'enum') == ['09:05', '11:40'],
        'SrppContext.slot enum 必須是字串 09:05／11:40')
assert!(%w[tradingDate slot policyBundleSha256].all? { |name| srpp_parameters.fetch(name).fetch('required') == true } &&
        %w[email view packageId sourceId].all? { |name| srpp_parameters.fetch(name).fetch('required') == false },
        'SRPP 參數必填性漂移')
assert!(srpp.dig('responses', '200', 'content', 'application/json', 'schema', 'oneOf') == [
          {'$ref' => '#/components/schemas/SrppSummaryResponse'},
          {'$ref' => '#/components/schemas/SrppEvidenceResponse'}
        ], 'SRPP 200 必須是 Summary／Evidence oneOf')
assert!(srpp.dig('responses', '200', 'headers', 'Cache-Control', 'schema') == {'type' => 'string', 'const' => 'private, no-store'},
        'SRPP 200 必須宣告 Cache-Control: private, no-store')
assert!(srpp.dig('responses', '405', 'headers', 'Allow', 'schema') == {'type' => 'string', 'const' => 'GET'},
        'SRPP 非 GET 必須由 gateway 回 Allow: GET')
assert!(srpp.dig('responses', '504') == {'$ref' => '#/components/responses/NginxGatewayTimeout'},
        'SRPP 504 必須引用既有 NginxGatewayTimeout')
assert!(srpp.dig('responses', '502', 'content').keys.to_set == Set['application/problem+json', 'text/html'],
        'SRPP 502 必須同時文件化 SrppProblem 與 Nginx HTML alternative')
%w[400 404 409 500 503].each do |status|
  assert!(srpp.dig('responses', status, 'content').keys == ['application/problem+json'] &&
          srpp.dig('responses', status, 'content', 'application/problem+json', 'schema') ==
            {'$ref' => '#/components/schemas/SrppProblem'},
          "SRPP #{status} 必須是 SrppProblem")
end
srpp_problem = schemas.fetch('SrppProblem')
assert!(srpp_problem.fetch('required') == %w[type title status detail instance code retryable] &&
        srpp_problem.fetch('additionalProperties') == false,
        'SrppProblem 必須是固定七欄 RFC 9457 object')
%w[/api/public/srpp/event-evidence/capture /api/public/srpp/daily-decision/evaluate].each do |path|
  capture_operation = openapi_routes.fetch(['POST', path])
  capture_operation.fetch('responses').each do |status, response|
    next if status.start_with?('2')

    # Task 481：事件證據的 422 EVIDENCE_REJECTED 另帶 errors[]／truncated，使用專用 schema；其餘維持七欄 problem。
    expected = path.end_with?('/capture') && status == '422' ? 'SrppEvidenceRejectedProblem' : 'SrppCaptureProblem'
    assert!(response.fetch('content').keys == ['application/problem+json'] &&
            response.dig('content', 'application/problem+json', 'schema') ==
              {'$ref' => "#/components/schemas/#{expected}"},
            "POST #{path} #{status} 必須是 #{expected}")
  end
end
# Task 485：停用決策端點的範例必須符合封閉請求，不可宣告不存在的成功收據。
decision = openapi_routes.fetch(['POST', '/api/public/srpp/daily-decision/evaluate'])
assert!(decision.dig('requestBody', 'content', 'application/json', 'schema') ==
          {'$ref' => '#/components/schemas/SrppDailyDecisionRequest'},
        'decision request 必須引用完整 SrppDailyDecisionRequest')
decision_request = schemas.fetch('SrppDailyDecisionRequest')
decision_fields = %w[ownerEmail tradingDate slot policyBundleSha256 swaggerSha256]
assert!(decision_request.fetch('additionalProperties') == false &&
        decision_request.fetch('required') == decision_fields.reject { |f| f == 'ownerEmail' } &&
        decision_request.fetch('properties').keys == decision_fields,
        'decision 佔位請求必須是五欄封閉且全部必填')
assert!(decision_request.fetch('properties').values.all? { |schema| schema['type'] == 'string' } &&
        decision_request.dig('properties', 'ownerEmail', 'format') == 'email' &&
        decision_request.dig('properties', 'tradingDate', 'format') == 'date' &&
        decision_request.dig('properties', 'slot', 'enum') == ['09:05', '11:40'],
        'decision 請求型別、日期、email 或 slot 契約漂移')
%w[policyBundleSha256 swaggerSha256].each do |name|
  assert!(decision_request.dig('properties', name, 'pattern') == '^[0-9a-f]{64}$',
          "decision #{name} 必須是小寫 hex64")
end
decision_example = decision.dig('requestBody', 'content', 'application/json', 'example')
assert!(decision_example.keys.to_set == decision_fields.to_set &&
        decision_example.values.all? { |value| value.is_a?(String) } &&
        decision_example.fetch('ownerEmail').match?(/\A[^@\s]+@[^@\s]+\.[^@\s]+\z/) &&
        Date.iso8601(decision_example.fetch('tradingDate')).iso8601 == decision_example.fetch('tradingDate') &&
        decision_request.dig('properties', 'slot', 'enum').include?(decision_example.fetch('slot')) &&
        %w[policyBundleSha256 swaggerSha256].all? { |name|
          Regexp.new(decision_request.dig('properties', name, 'pattern')).match?(decision_example.fetch(name)) },
        'decision example 必須符合五欄 schema')
assert!(%w[200 201 202].all? { |status| decision.fetch('responses').key?(status) }, 'Task488 必須宣告真實FINAL與CAPTURING回應')
# Task 481：capture 的 request／response 必須是完整、封閉的 schema（不得退回 {type: object}）。
capture = openapi_routes.fetch(['POST', '/api/public/srpp/event-evidence/capture'])
assert!(capture.dig('requestBody', 'content', 'application/json', 'schema') ==
          {'$ref' => '#/components/schemas/SrppEventEvidenceCaptureRequest'},
        'capture requestBody 必須引用 SrppEventEvidenceCaptureRequest')
%w[200 201].each do |status|
  assert!(capture.dig('responses', status, 'content', 'application/json', 'schema') ==
            {'$ref' => '#/components/schemas/SrppEventEvidenceBundleResponse'},
          "capture #{status} 必須引用 SrppEventEvidenceBundleResponse")
end
assert!(capture.dig('responses', '200', 'content', 'application/json', 'example', 'idempotentReplay') == true &&
        capture.dig('responses', '201', 'content', 'application/json', 'example', 'created') == true,
        'capture 200／201 example 必須分別是 replay 與首次建立')
capture_request = schemas.fetch('SrppEventEvidenceCaptureRequest')
assert!(capture_request.fetch('required') ==
          %w[tradingDate slot consumer decisionId policyBundleSha256 swaggerSha256 categories] &&
        capture_request.fetch('properties').keys ==
          %w[ownerEmail tradingDate slot analysisProfile consumer decisionId policyBundleSha256 swaggerSha256 categories officialEvents] &&
        capture_request.fetch('additionalProperties') == false,
        'SrppEventEvidenceCaptureRequest 欄位集合或必填漂移')
assert!(capture_request.dig('properties', 'slot', 'enum') == ['09:05', '11:40'] &&
        capture_request.dig('properties', 'consumer', 'enum') == %w[Claude Codex] &&
        capture_request.dig('properties', 'categories', 'maxItems') == 12 &&
        capture_request.dig('properties', 'officialEvents', 'maxItems') == 100,
        'SrppEventEvidenceCaptureRequest 列舉或數量上限漂移')
assert!(schemas.dig('SrppEventEvidenceSource', 'oneOf').map { |variant| variant.fetch('$ref') } == %w[
  #/components/schemas/SrppEventEvidenceNewsHeadlineSource
  #/components/schemas/SrppEventEvidenceApiResponseSource
  #/components/schemas/SrppEventEvidenceOfficialPageSource
], 'sources 必須是三種 kind 的 oneOf')
bundle_response = schemas.fetch('SrppEventEvidenceBundleResponse')
bundle_keys = %w[schemaVersion eventBundleId status created idempotentReplay identity rubricSha256 riskAssessment
                 officialEvents tradeAuthorization placesOrders eventBundleContentSha256]
assert!(bundle_response.fetch('required') == bundle_keys && bundle_response.fetch('properties').keys == bundle_keys &&
        bundle_response.dig('properties', 'tradeAuthorization', 'const') == false &&
        bundle_response.dig('properties', 'placesOrders', 'const') == false &&
        bundle_response.dig('properties', 'status', 'const') == 'FINAL',
        'SrppEventEvidenceBundleResponse 欄位或安全常數漂移')
assert!(bundle_response.dig('properties', 'rubricSha256', 'description')
          .include?('3a780e748aa3dc8cc94053178c378069fc54b3c10a6d1a09bd32c9bc0628f378'),
        'rubricSha256 必須揭露 SRPP_RISK_RUBRIC_V1 黃金值')
rejected = schemas.fetch('SrppEvidenceRejectedProblem')
assert!(rejected.fetch('properties').keys == %w[type title status detail instance code retryable errors truncated] &&
        rejected.fetch('required') == %w[type title status detail instance code retryable errors] &&
        rejected.dig('properties', 'code', 'const') == 'EVIDENCE_REJECTED' &&
        rejected.dig('properties', 'status', 'const') == 422 &&
        rejected.dig('properties', 'errors', 'maxItems') == 200,
        'SrppEvidenceRejectedProblem 必須是七欄＋errors[]（最多 200）＋選填 truncated')
assert!(schemas.dig('SrppEvidenceRejectedError', 'properties', 'code', 'enum') ==
          %w[UNKNOWN_CATEGORY MISSING_CATEGORY DUPLICATE_CATEGORY SCORE_OUT_OF_RANGE CITATION_NOT_FOUND SNAPSHOT_STALE
             SOURCE_NOT_ALLOWED SOURCE_PERIOD_INVALID SCORE_WITHOUT_EVIDENCE OFFICIAL_EVENT_INVALID],
        'SrppEvidenceRejectedError.code 列舉漂移')
capture_problem = schemas.fetch('SrppCaptureProblem')
assert!(capture_problem.fetch('required') == %w[type title status detail instance code retryable] &&
        capture_problem.fetch('properties').keys == %w[type title status detail instance code retryable errors] &&
        capture_problem.fetch('additionalProperties') == false,
        'SrppCaptureProblem 必須是固定七欄 RFC 9457 object，errors[] 為選填')
assert!(capture_problem.dig('properties', 'instance', 'enum') ==
          %w[/api/public/srpp/event-evidence/capture /api/public/srpp/daily-decision/evaluate],
        'SrppCaptureProblem.instance 必須是兩個 capture 公開路徑')
srpp_text = File.read(OPENAPI)
assert!(!srpp_text.include?('x-implementation-status') && !srpp_text.include?('尚未部署'),
        'SRPP 已發布契約不得保留 proposal 擴充欄位或尚未部署字樣')
assert!(!capture.fetch('description').include?('尚未實作') &&
        !decision.fetch('description').include?('尚未實作'),
        'capture與decision真實實作狀態必須如實描述')

deposit_snapshot = schemas.fetch('DepositSnapshot')
deposit_keys = %w[id bankId bankDisplayName depositType depositDisplayName amount originalAmount currency
                  annualInterestRate estimatedAnnualInterest notes updateMode processingDate]
assert!(deposit_snapshot.fetch('required') == deposit_keys &&
        deposit_snapshot.fetch('properties').keys == deposit_keys,
        'DepositSnapshot 必須完整揭露既有 updateMode 與 nullable processingDate，不得省略 required 欄位')
update_mode = deposit_snapshot.dig('properties', 'updateMode')
assert!(update_mode.fetch('type') == 'string' && update_mode.fetch('enum') == %w[MANUAL AUTO] &&
        update_mode.fetch('readOnly') == true,
        'DepositSnapshot.updateMode 必須是唯讀 MANUAL/AUTO string')
processing_date = deposit_snapshot.dig('properties', 'processingDate')
assert!(processing_date.fetch('type').sort == %w[null string] && processing_date.fetch('format') == 'date' &&
        processing_date.fetch('readOnly') == true,
        'DepositSnapshot.processingDate 必須是可空的唯讀 ISO date')
%w[TRANSIT_TWD TRANSIT_USD null Asia/Taipei 00:05 GET].each do |meaning|
  assert!(processing_date.fetch('description').include?(meaning),
          "DepositSnapshot.processingDate 必須說明 #{meaning} 語意")
end
deposit_examples = document.dig('components', 'examples', 'LatestAssetsSynthetic', 'value', 'snapshot', 'deposits')
assert!(deposit_examples.map { |deposit| deposit.fetch('updateMode') }.to_set == Set['MANUAL', 'AUTO'],
        'latest assets synthetic deposits 必須涵蓋 MANUAL 與 AUTO')
assert!(deposit_examples.any? { |deposit| deposit.fetch('processingDate').nil? } &&
        deposit_examples.any? { |deposit| !deposit.fetch('processingDate').nil? },
        'latest assets synthetic deposits 必須涵蓋 null 與已知 processingDate')
deposit_examples.each do |deposit|
  assert!(deposit.keys.to_set == deposit_keys.to_set,
          'latest assets synthetic deposit 不得缺欄位或額外漂移')
  date = deposit.fetch('processingDate')
  next if date.nil?

  assert!(%w[TRANSIT_TWD TRANSIT_USD].include?(deposit.fetch('currency')) &&
          date.is_a?(String) && date.match?(/\A\d{4}-\d{2}-\d{2}\z/) && Date.iso8601(date).iso8601 == date,
          '有 processingDate 的 synthetic deposit 必須是合法 ISO date 的在途款')
end
synthetic_snapshot = document.dig('components', 'examples', 'LatestAssetsSynthetic', 'value', 'snapshot')
assert!(deposit_examples.sum { |deposit| deposit.fetch('amount') } == synthetic_snapshot.fetch('totalDeposit'),
        'latest assets synthetic 存款與在途款合計必須吻合 totalDeposit')

stock_snapshot = schemas.fetch('StockSnapshot')
assert!(stock_snapshot.fetch('dependentRequired') == {'cashShares' => ['lentShares'], 'lentShares' => ['cashShares']},
        'StockSnapshot 必須成對揭露現股與出借股數')
%w[cashShares lentShares].each do |name|
  field = stock_snapshot.fetch('properties').fetch(name)
  assert!(!stock_snapshot.fetch('required').include?(name) && field['type'] == 'integer' &&
          field['format'] == 'int64' && field['minimum'] == 1 && field['maximum'] == 9_999_999_999 &&
          field['readOnly'] == true && !schemas.dig('LiveStock', 'properties').key?(name),
          "出借拆分 #{name} 僅能是快照列上的選填唯讀正整數")
end
assert!(%w[cashShares lentShares 可賣].all? { |term| stock_snapshot.dig('properties', 'shares', 'description').include?(term) } &&
        schemas.dig('LiveStock', 'properties', 'shares', 'description').include?('出借') &&
        paths.dig('/api/assets/latest', 'get', 'responses', '500', 'description').include?('出借'),
        '最新資產應區分合計持有與可賣股數，並說明出借無法核對時的錯誤契約')

commodity_batch = schemas.fetch('CommodityPriceBatchResponse')
assert!(commodity_batch.fetch('required') == %w[marketOpen quotes] &&
        commodity_batch.fetch('properties').keys == %w[marketOpen quotes] &&
        commodity_batch.fetch('additionalProperties') == false,
        'CommodityPriceBatchResponse 必須是封閉的 marketOpen/quotes immutable object')
assert!(commodity_batch.dig('properties', 'marketOpen', 'type') == 'boolean' &&
        commodity_batch.dig('properties', 'quotes', '$ref') == '#/components/schemas/CommodityPriceSlots',
        'CommodityPriceBatchResponse 必須宣告 boolean marketOpen 與 typed slots')
commodity_slots = schemas.fetch('CommodityPriceSlots')
assert!(commodity_slots.fetch('required') == %w[WTI BRENT GOLD] &&
        commodity_slots.fetch('properties').keys == %w[WTI BRENT GOLD] &&
        commodity_slots.fetch('additionalProperties') == false,
        'CommodityPriceSlots 必須固定依序存在 WTI/BRENT/GOLD 三個可空 slot')
commodity_slots.fetch('properties').each do |code, property|
  variants = property.fetch('anyOf')
  assert!(variants.length == 2 && variants.first['$ref'] == '#/components/schemas/CommodityPriceQuote' &&
          variants.last['type'] == 'null', "#{code} 必須是 typed quote 或 null slot")
end
commodity_quote = schemas.fetch('CommodityPriceQuote')
commodity_quote_keys = %w[commodityCode unit price change changePercent sessionDate quoteTime polledAt status dayHigh dayLow provider]
assert!(commodity_quote.fetch('required') == commodity_quote_keys &&
        commodity_quote.fetch('properties').keys == commodity_quote_keys &&
        commodity_quote.fetch('additionalProperties') == false,
        'CommodityPriceQuote 必須保留完整 immutable property 順序與封閉 shape')
assert!(commodity_quote.dig('properties', 'commodityCode', 'enum') == %w[WTI BRENT GOLD],
        'CommodityPriceQuote.commodityCode 必須只允許三個固定 commodity code')
assert!(commodity_quote.dig('properties', 'unit', 'enum') == %w[USD_PER_BARREL USD_PER_TROY_OUNCE],
        'CommodityPriceQuote.unit 必須文件化原油與黃金固定單位')
assert!(commodity_quote.dig('properties', 'price', 'exclusiveMinimum') == 0,
        'CommodityPriceQuote.price 必須為正數')
%w[change changePercent].each do |field|
  assert!(commodity_quote.dig('properties', field, 'type').sort == %w[null number],
          "CommodityPriceQuote.#{field} 必須明確 nullable number")
end
assert!(commodity_quote.dig('properties', 'sessionDate', 'format') == 'date' &&
        commodity_quote.dig('properties', 'quoteTime', 'format') == 'date-time' &&
        commodity_quote.dig('properties', 'polledAt', 'format') == 'date-time',
        'CommodityPriceQuote 必須保留 sessionDate 與兩個 RFC3339 instant')
assert!(commodity_quote.dig('properties', 'status', 'enum') == %w[LIVE STALE SETTLED],
        'CommodityPriceQuote.status 必須只允許已持久化的 LIVE/STALE/SETTLED')
%w[dayHigh dayLow].each do |field|
  assert!(commodity_quote.dig('properties', field, 'type').sort == %w[null number] &&
          commodity_quote.dig('properties', field, 'exclusiveMinimum') == 0,
          "CommodityPriceQuote.#{field} 必須是 nullable positive number")
end
commodity_problem = schemas.fetch('PublicCommodityPriceProblemDetail')
assert!(commodity_problem.fetch('additionalProperties') == false &&
        commodity_problem.fetch('required') == %w[type title status detail instance],
        'commodity BFF ProblemDetail 必須是無 extension 的固定 object')
assert!(commodity_problem.dig('properties', 'type', 'const') == 'about:blank' &&
        commodity_problem.dig('properties', 'instance', 'const') == '/api/public/commodity-prices',
        'commodity BFF ProblemDetail 必須固定 about:blank 與 instance path')
assert!(commodity_problem.dig('properties', 'title', 'enum') == [
          'Invalid commodity price request', 'Commodity prices downstream failure',
          'Commodity prices service unavailable', 'Commodity prices timeout'
        ], 'commodity BFF ProblemDetail title 必須是四個固定消毒標題')
assert!(commodity_problem.dig('properties', 'detail', 'enum') == [
          '不支援 query parameter 或 request body', '商品報價暫時無法取得',
          '商品報價服務暫時無法連線', '商品報價服務逾時'
        ], 'commodity BFF ProblemDetail detail 必須是四個固定消毒文案')

catalog = document.dig('components', 'schemas', 'MarketOption', 'properties')
expected_codes = %w[TWSE TPEX DJI SPX IXIC SOX FTSE DAX KOSPI N225]
expected_labels = ['台股集中市場', '台股櫃買市場', '道瓊工業', '標普 500', '那斯達克綜合',
                   '費城半導體', '英國富時 100', '德國 DAX', '韓國 KOSPI', '日經 225']
assert!(catalog.dig('value', 'enum') == expected_codes, 'MarketOption code catalog 順序漂移')
assert!(catalog.dig('label', 'enum') == expected_labels, 'MarketOption label catalog 順序漂移')
market_response = document.dig('components', 'schemas', 'MarketIndexResponse', 'properties')
assert!(market_response.dig('supportedMarkets', 'minItems') == 10 &&
        market_response.dig('supportedMarkets', 'maxItems') == 10,
        'MarketIndexResponse.supportedMarkets 必須固定 10 項')

# Requirement 108：兩條既有 quote path 只改 host response decorator，不新增 gateway route。
quote_list = openapi_routes.fetch(['GET', '/api/quotes'])
quote_one = openapi_routes.fetch(['GET', '/api/quotes/one'])
assert!(quote_list.fetch('parameters').map { |p| p.fetch('name') } == %w[market start end],
        '/api/quotes 必須只含 market/start/end 三個 query parameter')
assert!(quote_one.fetch('parameters').map { |p| p.fetch('name') } == %w[code market start end],
        '/api/quotes/one 必須只含 code/market/start/end 四個 query parameter')
assert!(quote_list.dig('responses', '200', 'content', 'application/json', 'schema') ==
          {'type' => 'array', 'items' => {'$ref' => '#/components/schemas/ListedLatestQuote'}},
        '/api/quotes 200 必須是既有 ListedLatestQuote array')
assert!(quote_one.dig('responses', '200', 'content', 'application/json', 'schema') ==
          {'$ref' => '#/components/schemas/DetailedLatestQuote'},
        '/api/quotes/one 200 必須精確引用 DetailedLatestQuote')

schemas = document.dig('components', 'schemas')
detailed = schemas.fetch('DetailedLatestQuote')
listed = schemas.fetch('ListedLatestQuote')
shared_quote = schemas.fetch('LatestQuoteShared')
raw_quote_keys = %w[stockCode stockName market price previousClose priceChange changePercent buyPrice sellPrice openPrice highPrice lowPrice volume tradingDate updatedAt closed source quoteStatus premiumDiscountPct]
assert!(shared_quote.fetch('required') == raw_quote_keys + %w[marketData quoteDetail bidLevels askLevels dividendHistory],
        'LatestQuoteShared required 必須保留原始 19 欄後 marketData/direct quote fields')
assert!(shared_quote.fetch('properties').keys == raw_quote_keys + %w[marketData quoteDetail bidLevels askLevels dividendHistory],
        'LatestQuoteShared property 宣告順序必須保留原始 19 欄、marketData、direct fields')
assert!(listed.dig('allOf', 0, '$ref') == '#/components/schemas/LatestQuoteShared' &&
        listed.fetch('unevaluatedProperties') == false && !listed.key?('additionalProperties'),
        'ListedLatestQuote 必須於 shared fields 評估後以 outer unevaluatedProperties 關閉額外欄位')
assert!(shared_quote.dig('properties', 'quoteDetail', '$ref') == '#/components/schemas/PublicQuoteDetail',
        'root quoteDetail 必須是 typed PublicQuoteDetail')
%w[bidLevels askLevels].each do |side|
  property = shared_quote.dig('properties', side)
  assert!(property['type'] == 'array' && property['maxItems'] == 5 &&
          property.dig('items', '$ref') == '#/components/schemas/BookSideLevel',
          "#{side} 必須是至多五筆 typed BookSideLevel")
end
assert!(shared_quote.dig('properties', 'dividendHistory', '$ref') == '#/components/schemas/PublicDividendHistory',
        'root dividendHistory 必須是 typed PublicDividendHistory')
assert!(detailed.fetch('allOf').length == 2 && detailed.dig('allOf', 0, '$ref') == '#/components/schemas/LatestQuoteShared' &&
        detailed.fetch('unevaluatedProperties') == false && !detailed.fetch('allOf').last.key?('additionalProperties'),
        'DetailedLatestQuote 必須與 additions 合併後才以 outer unevaluatedProperties 關閉額外欄位')
fubon_fields = %w[fubonSupported fubonAvailable fubonMessage fubonReceivedAt fubonBatchId fubonResponseStatus fubonFailureReason fubonReturnedOrderBook]
detailed_addition = detailed.fetch('allOf').last
assert!(detailed_addition.fetch('required') == fubon_fields && detailed_addition.fetch('properties').keys == fubon_fields,
        'DetailedLatestQuote 必須只追加去重 Fubon metadata/order-book fields')
assert!(detailed_addition.dig('properties', 'fubonResponseStatus', 'enum') == ['SUCCESS', 'FAILURE', nil],
        'Fubon response status 必須是 SUCCESS/FAILURE/null')
assert!(detailed_addition.dig('properties', 'fubonReturnedOrderBook', 'anyOf', 0, '$ref') == '#/components/schemas/FubonReturnedOrderBook',
        'Fubon returned book 必須是 typed schema，不能是 arbitrary JSON')

market_data = schemas.fetch('PublicQuoteMarketData')
assert!(market_data.fetch('required') == %w[chart quoteDetail etfConstituents dividends],
        'marketData 必須固定四個 child，不能省略或加入個人資料 child')
assert!(market_data.fetch('properties').keys == %w[chart quoteDetail etfConstituents dividends],
        'marketData 只能宣告四個公開市場 child')

chart = schemas.fetch('ChartMarketData')
assert!(chart.fetch('required') == %w[status message requestedStart requestedEnd series intraday],
        'ChartMarketData required shape 漂移')
assert!(chart.dig('properties', 'status', 'enum') == %w[AVAILABLE NO_DATA UNAVAILABLE],
        'ChartMarketData.status 必須是固定三態')
assert!(chart.dig('properties', 'message', 'type').sort == ['null', 'string'],
        'ChartMarketData.message 必須明確 nullable')
assert!(chart.dig('properties', 'series', '$ref') == '#/components/schemas/ChartSeries',
        'ChartMarketData.series 必須為 typed ChartSeries')

chart_latest = schemas.fetch('ChartLatest')
chart_latest_keys = %w[ma5 ma20 ma60 ma240 k d j9 k3d2 rsv prevK prevD prevJ9 prevK3d2 prevRsv ema12 ema26 dif macd osc rsi5 rsi10 bias10 bias20 b10b20 wr9 prevEma12 prevEma26 prevDif prevMacd prevRsi5 prevRsi10 prevBias10 prevBias20 prevB10b20 prevWr9]
assert!(chart_latest.fetch('required') == chart_latest_keys,
        'ChartLatest required 必須精確對應 Java record 欄位與大小寫')
assert!(chart_latest.fetch('properties').keys == chart_latest_keys,
        'ChartLatest properties 必須精確對應 Java record 欄位與大小寫')
assert!(chart_latest.fetch('additionalProperties') == false,
        'ChartLatest 不可用 loose additionalProperties')
chart_latest.fetch('properties').each do |name, property|
  assert!(property['type'].sort == %w[null number],
          "ChartLatest.#{name} 必須為 nullable number")
end

intraday = schemas.fetch('IntradayMarketData')
assert!(intraday.fetch('required') == %w[status message tradingDate ticks],
        'IntradayMarketData required shape 漂移')
assert!(intraday.dig('properties', 'status', 'enum') == %w[AVAILABLE NO_DATA UNAVAILABLE],
        'IntradayMarketData.status 必須是固定三態')
assert!(intraday.dig('properties', 'message', 'type').sort == ['null', 'string'] &&
        intraday.dig('properties', 'tradingDate', 'type').sort == ['null', 'string'],
        'IntradayMarketData message/tradingDate 必須明確 nullable')
assert!(intraday.dig('properties', 'ticks', 'type') == 'array' &&
        intraday.dig('properties', 'ticks', 'items', '$ref') == '#/components/schemas/IntradayTick',
        'IntradayMarketData.ticks 必須是 typed non-null array')

quote_detail = schemas.fetch('PublicQuoteDetail')
assert!(quote_detail.dig('properties', 'source', 'enum') == ['FUBON_BOOKS', 'YAHOO_TW', nil],
        'quoteDetail.source 必須只允許 FUBON_BOOKS／YAHOO_TW／null')
assert!(quote_detail.fetch('description').include?('FUBON_BOOKS') &&
        quote_detail.fetch('description').include?('YAHOO_TW'),
        'quoteDetail OpenAPI 必須明載富邦優先、Yahoo 備援')

etf = schemas.fetch('PublicEtfConstituents')
assert!(etf.dig('properties', 'holdings', 'items', '$ref') == '#/components/schemas/EtfConstituent',
        'etfConstituents.holdings 只能是公開發行人成分股 typed array')
assert!(schemas.fetch('EtfConstituent').dig('properties', 'shares', 'description').include?('不是個人'),
        'ETF shares 必須明確標示不是個人持股')

book_level = schemas.fetch('BookSideLevel')
assert!(book_level.fetch('required') == %w[price size] && book_level.fetch('additionalProperties') == false,
        'BookSideLevel 必須是封閉的 price/size typed object')
assert!(book_level.dig('properties', 'price', 'exclusiveMinimum') == 0 &&
        book_level.dig('properties', 'size', 'minimum') == 1,
        'BookSideLevel 必須只允許正價格與正量')
quote_detail = schemas.fetch('PublicQuoteDetail')
quote_source = quote_detail.dig('properties', 'source')
assert!(quote_source.fetch('enum') == ['FUBON_BOOKS', 'YAHOO_TW', nil],
        'PublicQuoteDetail.source 只能是 FUBON_BOOKS、YAHOO_TW 或 unavailable null')
assert!(quote_source.fetch('description').include?('FUBON_BOOKS') &&
        quote_source.fetch('description').include?('YAHOO_TW') &&
        quote_source.fetch('description').include?('null'),
        'PublicQuoteDetail.source 文件必須解釋兩個來源與 unavailable null')
assert!(quote_detail.dig('properties', 'levels', 'maxItems') == 5 &&
        quote_detail.dig('properties', 'levels', 'description').include?('恰好五筆'),
        'PublicQuoteDetail.levels 文件必須說明完整 snapshot 的五筆限制')
%w[bidLevels askLevels].each do |side|
  description = shared_quote.dig('properties', side, 'description')
  assert!(description.include?('FUBON_BOOKS') && description.include?('YAHOO_TW') &&
          description.include?('至多五筆'),
          "#{side} 文件必須說明兩個 approved source 與最大五筆")
end
assert!(quote_list.fetch('description').include?('每十秒') && quote_list.fetch('description').include?('Yahoo') &&
        quote_list.fetch('description').include?('request-time'),
        '/api/quotes 文件必須說明十秒 Fubon primary、Yahoo producer fallback 與 pure read')
assert!(quote_one.fetch('description').include?('FUBON_BOOKS') && quote_one.fetch('description').include?('YAHOO_TW') &&
        quote_one.fetch('description').include?('request-time'),
        '/api/quotes/one 文件必須說明兩個來源與不做 request-time vendor I/O')
dividend_history = schemas.fetch('PublicDividendHistory')
assert!(dividend_history.fetch('required') == %w[stockCode market source message rows annualSummaries],
        'PublicDividendHistory 必須有 annualSummaries')
assert!(dividend_history.dig('properties', 'annualSummaries', 'items', '$ref') ==
          '#/components/schemas/AnnualDividendSummary',
        'annualSummaries 必須是 typed AnnualDividendSummary array')
assert!(schemas.fetch('PublicDividendRow').dig('properties', 'cashYieldPct', 'type').sort == %w[null number],
        'PublicDividendRow.cashYieldPct 必須為 nullable number')
annual_dividend = schemas.fetch('AnnualDividendSummary')
assert!(annual_dividend.fetch('required') == %w[year cashDividend stockDividend cashYieldPct] &&
        annual_dividend.dig('properties', 'cashYieldPct', 'type').sort == %w[null number],
        'AnnualDividendSummary 必須有年度 cash/stock/cashYield fields')

radar_list = schemas.fetch('TradingRadarListResponse')
assert!(radar_list.fetch('properties').keys ==
          %w[ruleVersion actionPolicyVersion generatedAt market usMarket stocks skippedNonTwStocks publicInformation],
        'TradingRadarListResponse property order 必須對應首頁 DTO')
assert!(radar_list.dig('properties', 'stocks', 'items', '$ref') == '#/components/schemas/TradingRadarListStock',
        'TradingRadarListResponse.stocks 必須是 compact list rows')
radar_list_stock = schemas.fetch('TradingRadarListStock')
assert!(!radar_list_stock.fetch('properties').key?('evidence') &&
        !radar_list_stock.fetch('properties').key?('reasons') &&
        !radar_list_stock.fetch('properties').key?('dailyCandle'),
        'TradingRadarListStock 不可洩漏展開 evidence/reasons/K 棒 tree')
assert!(schemas.fetch('TradingRadarStockDetailResponse').dig('properties', 'stock', '$ref') ==
          '#/components/schemas/StockDecision',
        'TradingRadarStockDetailResponse.stock 必須精確重用完整 StockDecision')
technical_resolution = schemas.fetch('TechnicalResolution')
intraday_variants = technical_resolution.dig('properties', 'intraday', 'anyOf')
assert!(technical_resolution.fetch('required').include?('intraday') &&
        intraday_variants.any? { |variant| variant['$ref'] == '#/components/schemas/IntradayTechnicalResolution' } &&
        intraday_variants.any? { |variant| variant['type'] == 'null' },
        'TechnicalResolution.intraday 必須是 required nullable 的 typed child')
intraday_schema = schemas.fetch('IntradayTechnicalResolution')
assert!(intraday_schema.fetch('required') == %w[status observedAt ageSeconds oneMinute fiveMinute] &&
        intraday_schema.dig('properties', 'status', 'enum') == %w[AVAILABLE STALE UNAVAILABLE],
        'IntradayTechnicalResolution 必須描述 freshness 狀態與兩個 timeframe')
frame_schema = schemas.fetch('IntradayTechnicalFrame')
assert!(frame_schema.fetch('required') == %w[status timeframe sourceDate sourceTimestamp observedAt kdj macd bollinger] &&
        frame_schema.dig('properties', 'timeframe', 'enum') == %w[1 5],
        'IntradayTechnicalFrame 必須描述來源時間與完整三組指標')

transaction_response = schemas.fetch('PublicTransactionHistoryResponse')
assert!(transaction_response.fetch('properties').keys == %w[selection allTimeSummary summary yearSummaries records],
        'PublicTransactionHistoryResponse property order 必須對應 DTO')
transaction_record = schemas.fetch('PublicTransactionRecord')
assert!(transaction_record.fetch('properties').keys ==
          %w[id transactionType assetType assetName assetCode market currency channel tradeDate shares price amount fee transactionTax exchangeRate notes amountTwd year],
        'PublicTransactionRecord 必須保留精確 18 欄順序')
assert!(transaction_record.fetch('additionalProperties') == false,
        'PublicTransactionRecord 不可用 loose object')
assert!(schemas.fetch('TransactionHistorySelection').dig('properties', 'mode', 'enum') == %w[ALL YEAR DATE_RANGE],
        'TransactionHistorySelection.mode 必須是 strict enum')

calendar_response = schemas.fetch('PublicTradingCalendarResponse')
assert!(calendar_response.fetch('properties').keys ==
          %w[year generatedAt timezone availableYears minYear maxYear markets availability tradingDayCount holidays days marketStatus],
        'PublicTradingCalendarResponse property order 必須對應 DTO')
assert!(calendar_response.dig('properties', 'days', 'minItems') == 365 &&
        calendar_response.dig('properties', 'days', 'maxItems') == 366 &&
        calendar_response.dig('properties', 'days', 'items', '$ref') == '#/components/schemas/TradingCalendarDay',
        'calendar days 必須是完整 365/366 typed array')
calendar_markets = schemas.fetch('CalendarMarketDefinition')
assert!(calendar_markets.dig('properties', 'exchange', 'enum') == %w[TWSE NYSE LSE] &&
        calendar_markets.dig('properties', 'timezone', 'enum') ==
          %w[Asia/Taipei America/New_York Europe/London],
        'calendar 市場定義必須固定三交易所與 IANA timezone')
calendar_day = schemas.fetch('TradingCalendarDay')
%w[twTrading usTrading ukTrading twHoliday usHoliday ukHoliday].each do |field|
  assert!(calendar_day.dig('properties', field, 'type').sort == %w[boolean null],
          "TradingCalendarDay.#{field} 必須支援 authority unavailable 的 null")
end

# Task497: the two public responses are closed components, never a generic object escape hatch.
# Task626: the same exact route answers v1 or v2 by projectionVersion; both roots are closed components.
order_plan_200 = openapi_routes.fetch(['GET', '/api/public/srpp/order-plan']).dig('responses', '200', 'content', 'application/json', 'schema')
assert!(order_plan_200.fetch('oneOf').map { |part| part.fetch('$ref') } ==
          %w[#/components/schemas/SrppOrderPlanResponse #/components/schemas/SrppOrderPlanResponseV2],
        'order-plan 200 必須 oneOf 封閉 v1 SrppOrderPlanResponse 與 v2 SrppOrderPlanResponseV2')
order_plan_v2 = schemas.fetch('SrppOrderPlanResponseV2')
assert!(order_plan_v2['additionalProperties'] == false &&
        order_plan_v2.fetch('required') == %w[schemaVersion projectionVersion planId identity base asOf runStartedAt queryDeadline normalizedDecisions riskMode fundingCommitments funding refreshCaptures legs coverage executionScope tradeAuthorization placesOrders receiptRefs contentSha256] &&
        order_plan_v2.dig('properties', 'schemaVersion', 'const') == '2' && !order_plan_v2.fetch('properties').key?('derivedRisk') &&
        order_plan_v2.dig('properties', 'tradeAuthorization', 'const') == false && order_plan_v2.dig('properties', 'placesOrders', 'const') == false,
        'Task626 v2 root 必須封閉、schemaVersion 2、無 derivedRisk 且兩旗標固定 false')
leg_v2 = schemas.fetch('SrppOrderPlanLegV2')
assert!(leg_v2['additionalProperties'] == false &&
        leg_v2.fetch('required') == %w[legId market symbol action strategy refreshCandidate redecided verdict riskAffected baseLots baseUnits finalLots finalUnits finalLimitPrice finalAmount fees currency reasonCodes quoteCapture refreshCaptureRefs freshness settlement executable] &&
        leg_v2.dig('properties', 'executable', 'const') == false && leg_v2.dig('properties', 'reasonCodes', 'items', 'type') == 'string' && !leg_v2.dig('properties', 'reasonCodes', 'items').key?('enum'),
        'Task626 v2 leg 必須封閉、executable false、reasonCodes 為自由字串')
v2_parameters = openapi_routes.fetch(['GET', '/api/public/srpp/order-plan']).fetch('parameters').select { |parameter| %w[projectionVersion riskMode riskTotalScore riskAssessedCount riskMaxCategoryScore riskReceiptSha256 runStartedAt fundingCommitments].include?(parameter.fetch('name')) }
assert!(v2_parameters.length == 8 && v2_parameters.all? { |parameter| parameter.fetch('required') == false && parameter.fetch('in') == 'query' } &&
        v2_parameters.find { |parameter| parameter.fetch('name') == 'fundingCommitments' }.fetch('description').include?('D-182'),
        'Task626 八個 v2 query 參數 required:false，fundingCommitments 說明 D-182 台幣扣款')
assert!(openapi_routes.fetch(['GET', '/api/public/srpp/symbol-rule-facts']).dig('responses', '200', 'content', 'application/json', 'schema') ==
          {'$ref' => '#/components/schemas/SrppSymbolRuleFactsResponse'},
        'symbol-rule-facts 200 必須引用封閉 SrppSymbolRuleFactsResponse')
order_plan = schemas.fetch('SrppOrderPlanResponse')
assert!(order_plan['additionalProperties'] == false &&
        order_plan.fetch('required') == %w[schemaVersion planId identity base asOf normalizedDecisions derivedRisk legs coverage executionScope tradeAuthorization placesOrders receiptRefs contentSha256] &&
        order_plan.dig('properties', 'planId', '$ref') == '#/components/schemas/SrppSha256',
        'order-plan 必須封閉、含 64-hex planId 與全數 sealed root fields')
base = schemas.fetch('SrppProjectionBase')
assert!(base['additionalProperties'] == false && base.fetch('required') == %w[packageContentSha256 inputSnapshotSha256 inputSnapshotCapturedAt],
        'Task497 base 只能含 package/input/capture 三個 frozen binding')
leg = schemas.fetch('SrppOrderPlanLeg')
assert!(leg['additionalProperties'] == false &&
        leg.fetch('required') == %w[legId market symbol action verdict reasonCodes baseLots baseUnits finalLots finalUnits limitPrice amount quoteCapture freshness settlement executable] &&
        !leg.fetch('properties').keys.any? { |key| %w[moduleId index broker subaccount strategy currency status decision lots units finalLimitPrice finalAmount].include?(key) },
        'Task497 leg 不可洩漏 module/broker/subaccount 或非 sealed 欄位')
assert!(schemas.fetch('SrppProjectionCoverage').fetch('required') == %w[requestedCount completeCount partialCount unavailableCount notEvaluatedCount],
        'Task497 coverage 必須使用 sealed count names')
facts_response = schemas.fetch('SrppSymbolRuleFactsResponse')
assert!(facts_response['additionalProperties'] == false && facts_response.fetch('required') == %w[schemaVersion identity base symbols coverage executionScope tradeAuthorization placesOrders receiptRefs contentSha256],
        'symbol-rule-facts root 必須是 sealed response')
fact_names = %w[WEEK52_POSITION K D RSI5 BIAS10 WILLIAMS_R9 PREMIUM_PERCENT OVERHEAT_HIT LOW_HIT ENTRY_WATCH BUY_OBSERVATION SELL_OBSERVATION]
assert!(schemas.fetch('SrppSymbolRuleFact').dig('properties', 'name', 'enum') == fact_names &&
        schemas.fetch('SrppSymbolRuleFactsSymbol').dig('properties', 'facts', 'minItems') == 12 &&
        schemas.fetch('SrppSymbolRuleFactsSymbol').dig('properties', 'facts', 'maxItems') == 12,
        'symbol-rule-facts 必須封閉十二筆 ordered fact contract')
assert!(schemas.fetch('SrppSymbolRuleFact').dig('properties', 'status', 'enum') == %w[AVAILABLE NOT_EVALUATED UNAVAILABLE] &&
        schemas.fetch('SrppSymbolRuleFactsSymbol').dig('properties', 'status', 'enum') == %w[NOT_EVALUATED UNAVAILABLE],
        'Task497 A2 fact/symbol status enum 必須僅含 projection 實際可產生值')
order_example = openapi_routes.fetch(['GET', '/api/public/srpp/order-plan']).dig('responses', '200', 'content', 'application/json', 'example')
order_parameters = openapi_routes.fetch(['GET', '/api/public/srpp/order-plan']).fetch('parameters').to_h { |parameter| [parameter.fetch('name'), parameter.fetch('example')] }
assert!(order_example.keys.to_set == order_plan.fetch('required').to_set &&
        order_example.fetch('planId').match?(/\A[a-f0-9]{64}\z/) &&
        order_example.fetch('contentSha256').match?(/\A[a-f0-9]{64}\z/) &&
        order_example.fetch('legs').length == 1 &&
        order_example.fetch('legs').first.keys.to_set == leg.fetch('required').to_set,
        'Task497 A1 200 example 必須是完整 sealed root、leg 與 hash 形狀，不能截斷 required fields')
assert!(%w[consumer tradingDate reportSlot policyBundleSha256 swaggerSha256].all? { |field| order_parameters.fetch(field) == order_example.fetch('identity').fetch(field) } &&
        order_parameters.fetch('asOf') == order_example.fetch('asOf') &&
        order_parameters.fetch('decisions') == 'ASSET_RECONCILIATION.0~ADOPT',
        'Task497 A1 query example 必須與 identity、asOf 及 normalized decision 完全一致')
order_address = {'identity' => order_example.fetch('identity'), 'base' => order_example.fetch('base'), 'asOf' => order_example.fetch('asOf'), 'normalizedDecisions' => order_example.fetch('normalizedDecisions')}
order_hashable = order_example.dup
order_hashable.delete('contentSha256')
assert!(order_example.fetch('planId') == Digest::SHA256.hexdigest(task497_jcs(order_address)) &&
        order_example.fetch('contentSha256') == Digest::SHA256.hexdigest(task497_jcs(order_hashable)),
        'Task497 A1 example 的 planId/contentSha256 必須由 sealed body 的 JCS 實際重算')
facts_example = openapi_routes.fetch(['GET', '/api/public/srpp/symbol-rule-facts']).dig('responses', '200', 'content', 'application/json', 'example')
example_fact = facts_example.fetch('symbols').first.fetch('facts')
fact_schema = schemas.fetch('SrppSymbolRuleFact')
assert!(facts_example.keys.to_set == facts_response.fetch('required').to_set &&
        facts_example.fetch('contentSha256').match?(/\A[a-f0-9]{64}\z/) &&
        example_fact.length == 12 &&
        example_fact.map { |fact| fact.fetch('name') } == fact_names &&
        example_fact.all? { |fact| fact.keys.to_set == fact_schema.fetch('required').to_set } &&
        example_fact.select { |fact| fact.fetch('status') == 'AVAILABLE' }.all? { |fact|
          fact.fetch('asOf') == facts_example.fetch('base').fetch('inputSnapshotCapturedAt') &&
            fact.fetch('receiptRefs').length == 1 &&
            fact.fetch('receiptRefs').first.fetch('kind') == 'SOURCE' &&
            fact.fetch('receiptRefs').first.fetch('capturedAt') <= fact.fetch('asOf')
        },
        'Task497 A2 200 example 必須是完整 12-fact sealed response，並呈現 T2 不晚於 T1 的 receipt binding')
facts_hashable = facts_example.dup
facts_hashable.delete('contentSha256')
assert!(facts_example.fetch('contentSha256') == Digest::SHA256.hexdigest(task497_jcs(facts_hashable)),
        'Task497 A2 example 的 contentSha256 必須由 sealed body 的 JCS 實際重算')

reachable_schemas = reachable_schema_names(document)
assert!(reachable_schemas.length == 272,
        "全量 strict audit 預期 272 個 reachable component schema，實際為 #{reachable_schemas.length}")
reachable_schemas.each do |name|
  assert_schema_descriptions!(schemas.fetch(name), "components.schemas.#{name}")
end

# The user-facing Markdown renderer publishes every declared component, not only schemas currently
# reached by a success response.  Error/legacy response classes are therefore contractual too: a
# later route may reference them without silently losing every attribute's explanation.
schemas.each do |name, schema|
  assert_schema_descriptions!(schema, "components.schemas.#{name}")
end
document.dig('components', 'responses').each do |name, response|
  concrete_description!(response, "components.responses.#{name}", 'response')
  response.fetch('content', {}).each do |media_type, media|
    assert!(media['schema'].is_a?(Hash), "components.responses.#{name} #{media_type}: 缺 response schema")
  end
end

forbidden = %w[configuredAdmin personalHoldings portfolio assetSnapshot user account broker costPrice investmentCost currentValue transaction allocation advice]
forbidden.each do |field|
  assert!(!shared_quote.fetch('properties').key?(field) &&
          !detailed_addition.fetch('properties').key?(field) && !market_data.fetch('properties').key?(field),
          "公開 quote schema 不可含個人資料欄位 #{field}")
end

nginx = File.read(NGINX)
assert!(nginx.scan(/set \$quotes_upstream bff:8080;/).length == 2,
        '兩條 exact quote gateway location 都必須改 proxy BFF')
assert!(!nginx.match?(/location = \/api\/quotes \{[^}]*external-materials-service:8080/m) &&
        !nginx.match?(/location = \/api\/quotes\/one \{[^}]*external-materials-service:8080/m),
        'quote gateway 不可仍直接送 external-materials')

frontend_nginx = File.read(FRONTEND_NGINX)
frontend_nginx_app = File.read(FRONTEND_NGINX_APP)
assert!(frontend_nginx.include?('include /etc/nginx/includes/frontend-app.conf;'),
        'frontend TLS server 必須 include 共用 application route 設定')
MANIFEST.each_key do |(_method, path)|
  next if path.include?('{idempotencyKey}')
  assert!(frontend_nginx_app.include?("location = #{path} { return 404; }"),
          "frontend 必須 exact deny 9090 route #{path}")
end
bff_security = File.read(BFF_SECURITY)
archive = openapi_routes.fetch(['POST', '/api/srpp/investment-reports'])
assert!(archive.fetch('security') == [{'InvestmentReportArchiveToken' => []}] &&
        document.dig('components', 'securitySchemes', 'InvestmentReportArchiveToken', 'name') ==
          'X-SRPP-Report-Archive-Token', 'archive 必須宣告獨立服務 token')
assert!(bff_security.include?('.pathMatchers(HttpMethod.POST, "/api/srpp/investment-reports").permitAll()') &&
        bff_security.include?('.pathMatchers("/api/bff/investment-reports", "/api/bff/investment-reports/**")'),
        'archive POST 和管理介面讀取必須分開設定權限')
%w[/api/public/trading-radar/stock /api/public/trading-radar/details /api/public/transactions /api/public/trading-calendar /api/public/commodity-prices
   /api/public/srpp/daily-context /api/public/srpp/calculation-context
   /api/public/srpp/calculations /api/public/srpp/market-facts
   /api/public/srpp/completed-technicals /api/public/srpp/technical-series /api/public/srpp/report-calculations].each do |path|
  assert!(bff_security.include?("\"#{path}\""), "BFF SecurityConfig 缺 exact anonymous GET #{path}")
end

# Task 489: strict immutable report packages, complete nested classes and module identity union.
report = openapi_routes.fetch(['GET', '/api/public/srpp/report-calculations'])
assert!(report.fetch('parameters').map { |p| p.fetch('name') } ==
          %w[email consumer tradingDate reportSlot policyBundleSha256 swaggerSha256 calculationRunId], 'report exact query parameter set')
assert!(!report.key?('requestBody') && report.fetch('description').include?('零計算/producer/worker/vendor/DB或Redis寫入/通知/email/券商交易') && report.fetch('description').include?('純讀當前同owner'), 'report GET cannot accept input or calculate')
assert!(report.dig('responses', '200', 'content', 'application/json', 'schema', '$ref') == '#/components/schemas/SrppReportCalculations', 'report response typed envelope')
report_fields = %w[schemaVersion calculationRunId status identity authorityRevision sharedCalculationId inputSnapshot modules coverage executionScope tradeAuthorization placesOrders contentSha256]
assert!(schemas.fetch('SrppReportCalculations').fetch('required') == report_fields, 'report complete envelope field identity')
report_modules = schemas.fetch('SrppReportModule').fetch('oneOf').map { |v| schemas.fetch(v.fetch('$ref').split('/').last) }
expected_report_module_ids = %w[ASSET_RECONCILIATION ALLOCATION_GAP FUNDING_CAPACITY CASH_INCOME PAYROLL_CASHFLOW BOND_D130_D195 DIVIDEND_TOPUP CORE_SELL_GUARD STRATEGIC_BUY_GATES GLOBAL_EQUITY_PACE ROTATION_AND_REGIME_CAPACITY SHORT_TERM_AND_US_TACTICAL]
assert!(report_modules.map { |m| m.dig('properties', 'moduleId', 'const') } == expected_report_module_ids, 'exact twelve typed report modules')
report_modules.each do |m|
  assert!(m.fetch('required') == %w[moduleId status formulaVersion scope data missing reasonCodes inputRefs receipts], 'each report module complete fields')
  data = schemas.fetch(m.dig('properties','data','$ref').split('/').last)
  assert!(data.fetch('required') == %w[facts legs ranking eventEvidenceIntegrationStatus] && data.fetch('additionalProperties') == false, 'report module data cannot be opaque')
  assert!(data.dig('properties','eventEvidenceIntegrationStatus','const') == 'NOT_BOUND', 'consumer event semantics not falsely included')
end
assert!(schemas.fetch('SrppReportLeg').fetch('required') == %w[symbol market broker subaccount strategy status action lots units limitPrice amount currency fees netProfitSpace rankingReason blockingReasons receipts], 'complete leg numeric and gate contract')
assert!(schemas.fetch('SrppReportReceipt').fetch('required') == %w[ruleId calculatorVersion inputRefs status reason values scope], 'gate receipts must be typed')
%w[SrppReportFact SrppReportFactAssetReconciliation SrppReportFactFundingCapacity].each do |name|
  branches = schemas.fetch(name).dig('properties', 'unit', 'anyOf')
  assert!(branches.any? { |b| b['enum'] == %w[PERCENT RATIO LOTS SHARES BOOLEAN YEARS COUNT] } &&
          branches.any? { |b| b['pattern'] == '^[A-Z]{3}$' }, 'report strict fixed units or ISO3 money currency')
end
{
  'SrppReportFactAssetReconciliation' => %w[bankCurrencyBalanceOriginal bankCurrencyBalanceTwd bankCurrencyPayableOriginal bankCurrencyReceivableOriginal],
  'SrppReportFactCashIncome' => %w[spendableSgovGross domesticDividend domesticInterest savingsInterest otherDomesticIncome overseasIncome creditableForeignTax nhiChargeableIncome taxCalculation annualTaxPrepayments],
  'SrppReportFactPayrollCashflow' => %w[paymentCount payrollDetail calendarYearPayroll pensionReceipt],
  'SrppReportFactGlobalEquityPace' => %w[consecutiveShortfalls ceilingLots remainingDayShares remainingWeekShares minOrderShares ceilingShares],
  'SrppReportFactRotationAndRegimeCapacity' => %w[nextBatch settledReserve overdueReserve]
}.each { |name, fields| assert!((fields - schemas.fetch(name).dig('properties', 'name', 'enum')).empty?, 'report complete formal fact names') }
assert!(schemas.fetch('SrppReportLeg').dig('properties', 'market', 'description').include?('SATELLITE_BUILD_D234') &&
        schemas.fetch('SrppReportLeg').dig('properties', 'market', 'description').include?('FX_CONVERSION'), 'Task 623: the only US individual leg is the D-234 VT build ceiling with FX_CONVERSION')
assert!(schemas.fetch('SrppReportLeg').dig('properties', 'receipts', 'description').include?('AFTER_CLOSE_INITIALIZATION_NON_EXECUTABLE'), 'Task 623: after-close satellite legs are named non-executable')
assert!(schemas.fetch('SrppReportLeg').dig('properties', 'units', 'description').include?('SHORT_TERM_D173/BOND_SHORT_TERM_D185') &&
        schemas.fetch('SrppReportLeg').dig('properties', 'units', 'description').include?('9007199254740991'), 'TW short uses positive safe integer units only in exact strategies')
assert!(schemas.fetch('SrppReportModulePayrollCashflow').fetch('description').include?('projection') &&
        schemas.fetch('SrppReportModuleCashIncome').fetch('description').include?('凍結年度估算'), 'report arithmetic precision is distinct from actual income or official future year rules')
report_problem = schemas.fetch('SrppReportProblem')
assert!(report_problem.fetch('required') == %w[type title status detail instance code retryable] && report_problem.fetch('additionalProperties') == false, 'report RFC9457 exact seven fields')
assert!(schemas.dig('SrppReportSourceVector','additionalProperties','$ref') == '#/components/schemas/SrppReportSourceReceipt', 'raw source payload hash refs typed')
assert!(schemas.dig('SrppReportInputSnapshot','properties','inputBundleJcs','description').include?('BFF必須parse並重算'), 'raw JCS cannot be an unvalidated black box')

renderer = File.join(ROOT, 'scripts/render-9090-openapi-docs.rb')
assert!(system('ruby', renderer, '--check', '--asset-only'), 'OpenAPI Markdown renderer asset-only --check 必須通過且不讀寫 SRPP')

# Task 504：預設／asset-only renderer 不得讀寫 SRPP；SRPP 第三份 mirror 只能在指定乾淨 feature
# worktree 的 --srpp-root release gate 驗證，不能用本 repo 單元測試偷偷接觸 primary checkout。
swagger_copies = [File.join(ROOT, 'docs/openapi/9090-api-swagger.md'),
                  File.join(ROOT, 'backend/src/main/resources/srpp/9090-api-swagger.md')]
swagger_copies.each { |copy| assert!(File.file?(copy), "缺 9090 Swagger Markdown：#{copy}") }
assert!(swagger_copies.map { |copy| Digest::SHA256.file(copy).hexdigest }.uniq.length == 1,
        "9090 Swagger Markdown 各份必須位元組一致：#{swagger_copies.join(', ')}")

assert!(frontend_nginx_app.include?('daily-report-mail/[A-Za-z0-9]'), 'frontend 必須 deny SRPP mail key regex path')
puts 'PASS: 9090 gateway/OpenAPI 二十九條 parity、response manifest、parameters、examples、strict schemas 與 generated docs 完整'

# Task487/488: closed intraday metadata and immutable SRPP receipt schemas.
%w[StockDecision TradingRadarListStock].each do |name|
  schema = schemas.fetch(name)
  assert!(schema.fetch('required').include?('intradayCandleConfirmation'), "#{name} requires intraday metadata")
  variants = schema.dig('properties', 'intradayCandleConfirmation', 'anyOf')
  assert!(variants.any? { |v| v['$ref'] == '#/components/schemas/IntradayCandleConfirmation' } && variants.any? { |v| v['type'] == 'null' }, 'intraday metadata must be nullable typed reference')
end
confirmation = schemas.fetch('IntradayCandleConfirmation')
assert!(confirmation.fetch('required') == %w[status reason sourceDate observedAt lastCompletedAt fiveMinuteAt oneMinuteAt aggregationSource] && confirmation.fetch('additionalProperties') == false, 'intraday exact eight fields')
assert!(confirmation.dig('properties', 'status', 'enum') == %w[CONFIRMED WAIT UNAVAILABLE NOT_APPLICABLE], 'intraday status closed enum')
assert!(confirmation.dig('properties', 'aggregationSource', 'enum') == ['LOCAL_AGGREGATED_FUBON_1M', nil], 'intraday source closed enum')
%w[observedAt lastCompletedAt fiveMinuteAt oneMinuteAt].each { |f| assert!(confirmation.dig('properties', f, 'format') == 'date-time', 'intraday UTC end instant format') }
%w[200 201].each { |status| assert!(decision.dig('responses', status, 'content', 'application/json', 'schema', '$ref') == '#/components/schemas/SrppDailyDecisionResponse', 'FINAL typed response') }
assert!(decision.dig('responses', '202', 'content', 'application/json', 'schema', '$ref') == '#/components/schemas/SrppDailyDecisionCapturing', 'CAPTURING typed response')
assert!(schemas.dig('SrppCaptureProblem', 'properties', 'code', 'enum').include?('RUN_METADATA_MISMATCH'), 'metadata mismatch registered')

# Tasks 492／494／495／501：機器契約仍獨立解析 refs，Markdown 統一發布。
observation = YAML.safe_load(File.read(File.join(ROOT, 'docs/openapi/ai-flow-observation-api.yaml')), permitted_classes: [], aliases: false)
assert!(observation.fetch('openapi') == '3.1.0', '觀測契約使用 OpenAPI 3.1 的 JSON Schema 條件')
assert!(observation.dig('info', 'version') == '1.4.0', 'Task508 觀測契約版本固定1.4.0')
assert!(observation.fetch('paths').keys == ['/api/srpp/ai-flow/events'], '觀測 paths 只能唯一exact route')
observer_op = observation.dig('paths', '/api/srpp/ai-flow/events', 'post')
assert!(observer_op && observation.dig('paths', '/api/srpp/ai-flow/events').keys == ['post'], '觀測只宣告POST')
assert!(!operation_ids.include?(observer_op.fetch('operationId')), '跨文件operationId不可重複')
assert!(gateway_set.size == 30 && gateway_set.count { |method, _| method == 'GET' } == 24 && gateway_set.count { |method, _| method == 'POST' } == 6, 'union必須30 pairs /24GET/6POST')
# Mail POST and the single documented child GET share one Serve handler.
serve = File.read(File.join(ROOT, 'scripts/configure-tailscale-api-gateway.sh'))
serve_paths = serve.scan(%r{^  '(/api/[^']+)'$}).flatten
expected_serve = gateway_set.map { |_, path| path.delete_suffix('/{idempotencyKey}') }.uniq.sort
assert!(serve_paths.sort == expected_serve && serve_paths.length == 29,
        'Tailscale Serve 的 29 個 handler 必須與金融及觀測 gateway 路徑完全一致')
walk(observation) { |node| resolve_ref(observation, node['$ref']) if node.is_a?(Hash) && node.key?('$ref') }
observation.dig('components', 'schemas').each do |name, schema|
  assert!(schema.fetch('additionalProperties') == false, "#{name}: 觀測DTO必須閉合")
  assert_schema_descriptions!(schema, "observation.#{name}")
end
tool_call_schema = observation.dig('components', 'schemas', 'AiFlowToolCall')
assert!(tool_call_schema.fetch('required') == %w[name innerNames parameters parametersChars truncated redactedCount], 'toolCall六個core欄位必須必填且sourceTruncated選填')
assert!(tool_call_schema.fetch('additionalProperties') == false, 'toolCall必須閉合')
assert!(tool_call_schema.dig('properties', 'name', 'minLength') == 1 && tool_call_schema.dig('properties', 'name', 'maxLength') == 64 && tool_call_schema.dig('properties', 'name', 'pattern') == '^[A-Za-z0-9][A-Za-z0-9_.:-]{0,63}$', 'toolCall名稱必須採完整白名單格式')
assert!(tool_call_schema.dig('properties', 'innerNames', 'maxItems') == 8 && tool_call_schema.dig('properties', 'innerNames', 'uniqueItems') == true && tool_call_schema.dig('properties', 'innerNames', 'items', 'maxLength') == 64, 'toolCall內含名稱必須有限且不重複')
assert!(tool_call_schema.dig('properties', 'parameters', 'maxLength') == 16_384, 'toolCall參數上限必須是16384 Unicode code point')
assert!(tool_call_schema.dig('properties', 'parametersChars', 'minimum') == 0 && tool_call_schema.dig('properties', 'parametersChars', 'maximum') == 2_147_483_647, 'toolCall處理後字元數必須為32位非負整數')
assert!(tool_call_schema.dig('properties', 'redactedCount', 'minimum') == 0 && tool_call_schema.dig('properties', 'redactedCount', 'maximum') == 100_000, 'toolCall遮蔽計數必須有cap')
assert!(tool_call_schema.dig('properties', 'sourceTruncated', 'type') == 'boolean' && tool_call_schema.dig('properties', 'sourceTruncated', 'const') == true, 'sourceTruncated只能選填true')
event_schema = observation.dig('components', 'schemas', 'AiFlowEvent')
assert!(event_schema.dig('properties', 'toolCall', '$ref') == '#/components/schemas/AiFlowToolCall' && !event_schema.fetch('required').include?('toolCall'), 'Event.toolCall必須選填且使用閉合toolCall schema')
choice_set_schema = observation.dig('components', 'schemas', 'AiFlowChoiceSet')
choice_option_schema = observation.dig('components', 'schemas', 'AiFlowChoiceOption')
assert!(event_schema.dig('properties', 'choiceSet', '$ref') == '#/components/schemas/AiFlowChoiceSet' && !event_schema.fetch('required').include?('choiceSet'), 'Event.choiceSet必須選填且使用閉合choiceSet schema')
assert!(choice_set_schema.fetch('additionalProperties') == false && choice_set_schema.fetch('required') == %w[title selectedOptionId options], 'choiceSet必須閉合且三個核心欄位必填')
assert!(choice_set_schema.dig('properties', 'options', 'minItems') == 2 && choice_set_schema.dig('properties', 'options', 'maxItems') == 8, 'choiceSet候選數必須為2至8')
assert!(choice_option_schema.fetch('additionalProperties') == false && choice_option_schema.fetch('required') == %w[optionId label toolName parameters parametersChars truncated redactedCount], 'choice option必須閉合且參數metadata完整')
assert!(choice_option_schema.dig('properties', 'label', 'maxLength') == 100 && choice_option_schema.dig('properties', 'parameters', 'maxLength') == 16_384, 'choice option文字與參數上限必須明示')
decision_schema = observation.dig('components', 'schemas', 'AiFlowPublicDecision')
public_option = observation.dig('components', 'schemas', 'AiFlowPublicDecisionOption')
assert!(event_schema.dig('properties', 'publicDecision', '$ref') == '#/components/schemas/AiFlowPublicDecision' && !event_schema.fetch('required').include?('publicDecision'), 'Task508 publicDecision選填不nullable')
assert!(decision_schema.fetch('required') == %w[source decisionId topic options selectedOptionId] && decision_schema.dig('properties','source','const') == 'LLM_PUBLIC_SUMMARY_V1', '公開摘要閉合版本及五個必填欄位')
assert!(decision_schema.dig('properties','options','minItems') == 1 && decision_schema.dig('properties','options','maxItems') == 32, '完整公開候選1至32筆')
assert!(public_option.fetch('required') == %w[id label action reason evidenceRefs toolCall] && public_option.dig('properties','reason','maxLength') == 500 && public_option.dig('properties','evidenceRefs','maxItems') == 3, '公開候選理由、依據及擬議工具契約')
example_tool_call = observer_op.dig('requestBody', 'content', 'application/json', 'example', 'events').find { |event| event['toolCall'] }
assert!(example_tool_call && example_tool_call['eventKind'] == 'START' && example_tool_call.dig('toolCall', 'parameters') == '{"cmd":"date"}' && example_tool_call.dig('toolCall', 'parametersChars') == 14, '觀測request example必須提供無害的START toolCall')
assert!(example_tool_call.dig('choiceSet', 'selectedOptionId') == 'current-date' && example_tool_call.dig('choiceSet', 'options').size == 2, '觀測request example必須提供無害的公開候選集合')

# 此 matcher 只驗本次 identity 條件所使用的 JSON Schema keywords，不冒充完整 schema engine。
# 從實際 YAML 讀 oneOf/const/enum/required/closure，正反例必須經條件運算；不能只比對描述。
def observer_identity_condition_matches?(schema, value)
  assert!((schema.keys - %w[description type additionalProperties required properties enum const oneOf]).empty?,
          'identity condition 新增 keyword 時，必須同步擴充這個有界測試 matcher')
  return false if schema.key?('const') && value != schema['const']
  return false if schema.key?('enum') && !schema.fetch('enum').include?(value)
  if schema['type'] == 'object' || schema.key?('properties') || schema.key?('required')
    return false unless value.is_a?(Hash)
    return false unless Array(schema['required']).all? { |key| value.key?(key) }
    properties = schema.fetch('properties', {})
    return false if schema['additionalProperties'] == false && !(value.keys - properties.keys).empty?
    return false unless properties.all? { |key, condition| !value.key?(key) || observer_identity_condition_matches?(condition, value[key]) }
  elsif schema['type'] == 'string'
    return false unless value.is_a?(String)
  end
  return false if schema.key?('oneOf') && schema.fetch('oneOf').count { |branch| observer_identity_condition_matches?(branch, value) } != 1
  true
end

run_schema = observation.dig('components', 'schemas', 'AiFlowRunMetadata')
assert!(run_schema.fetch('oneOf').size == 2, '台股相容與美股exact identity 必須是互斥的兩個分支')
assert!(run_schema.dig('properties', 'reportSlot', 'enum') == ['09:05', '12:00', '11:40', '22:00'], '四個reportSlot必須閉合')
assert!(run_schema.dig('properties', 'automationId', 'enum') == %w[codex-srpp-09-30 codex-srpp srpp-0905-claude srpp-1150-claude 22-00], '只新增已查證的exact美股ID')
identity_schema = {
  'type' => run_schema.fetch('type'),
  'additionalProperties' => run_schema.fetch('additionalProperties'),
  'required' => run_schema.fetch('required') & %w[consumer reportSlot automationId],
  'properties' => %w[consumer reportSlot automationId].to_h { |key|
    field = run_schema.fetch('properties').fetch(key)
    [key, field.select { |name, _| %w[type enum const].include?(name) }]
  },
  'oneOf' => run_schema.fetch('oneOf')
}
assert!(identity_schema.fetch('required') == %w[consumer reportSlot automationId], '三個identity欄位必須從原schema維持必填')
%w[Codex Claude].product(['09:05', '12:00', '11:40'], %w[codex-srpp-09-30 codex-srpp srpp-0905-claude srpp-1150-claude]).each do |consumer, slot, automation|
  assert!(observer_identity_condition_matches?(identity_schema, { 'consumer' => consumer, 'reportSlot' => slot, 'automationId' => automation }), '不得新增舊台股schema配對限制')
end
us_identity = { 'consumer' => 'Codex', 'reportSlot' => '22:00', 'automationId' => '22-00' }
assert!(observer_identity_condition_matches?(identity_schema, us_identity), '合法每日美股identity必須被schema接受')
invalid_identities = [us_identity.merge('consumer' => 'Claude')]
['09:05', '12:00', '11:40'].each { |slot| invalid_identities << us_identity.merge('reportSlot' => slot) }
%w[codex-srpp-09-30 codex-srpp srpp-0905-claude srpp-1150-claude 22-00-2 srpp-codex].each { |id| invalid_identities << us_identity.merge('automationId' => id) }
%w[consumer reportSlot automationId].each { |field| invalid_identities << us_identity.reject { |key, _| key == field } }
invalid_identities << us_identity.merge('reportSlot' => 'US')
invalid_identities << us_identity.merge('consumer' => 'Other')
invalid_identities << us_identity.merge('ownerUserId' => 7)
invalid_identities.each { |identity| assert!(!observer_identity_condition_matches?(identity_schema, identity), '美股雙向binding／closed identity負例必須被schema拒絕') }
assert!(observer_op.dig('responses').keys.to_set == %w[200 201 400 401 403 405 409 410 413 415 500 502 503 504].to_set, '完整觀測response status')
assert!(observer_op.dig('security') == [{'AiFlowToken' => []}], '專用觀測token security')
assert!(observation.dig('components','securitySchemes','AiFlowToken','name') == 'X-AI-Flow-Token', 'exact觀測header')
assert!(frontend_nginx_app.include?('location = /api/srpp/ai-flow/events { return 404; }'), 'frontend exact deny AI ingress')
assert!(bff_security.include?('"/api/srpp/ai-flow/events"') && bff_security.include?('"/api/bff/ai-flow/**"'), 'BFF producer及ADMIN頁路徑授權')
unified_markdown = File.read(swagger_copies.first)
assert!(unified_markdown.include?('| 對外路徑 | 30 條：24 個 `GET`、6 個 `POST` |'), '統一 Swagger 完整30pairs')
assert!(unified_markdown.include?('`GET /api/public/srpp/order-plan`') && unified_markdown.include?('`GET /api/public/srpp/symbol-rule-facts`'), '統一 Swagger 包含 Task497 兩支唯讀路徑')
assert!(system('ruby', File.join(ROOT, 'scripts/render-ai-flow-openapi-docs.rb'), '--check'), '獨立觀測renderer parity')
puts 'PASS: 金融29+觀測1獨立契約/union30/strict schemas/US雙向identity條件/統一文件發布身份'

# Task542: independently exported US contract mirrors must preserve exact bytes.
us_schema_json, us_schema_status = IO.popen(['ruby', File.join(ROOT, 'scripts/export-srpp-us-consumer-schema.rb')], &:read).then { |out| [out, $?.success?] }
assert!(us_schema_status, 'US consumer schema exporter succeeds')
%w[spec/fixtures/srpp_us_report_calculations_schema.json bff/src/main/resources/srpp/us-report-schema.json].each do |rel|
  assert!(File.binread(File.join(ROOT,rel))==us_schema_json.b, 'US consumer/BFF schema exact bytes differ: '+rel)
end

# Task588 / D218 keeps the existing fact wire closed while adding six scoped identities.
d218_topup_names = %w[referenceHigh drawdownPct tierLots targetGap normalizedGap remainingDailyLots remainingWeeklyLots d218ObservedNoNewLowSessions d218Stabilized d218AnchorLow d218UsedBudget d218CumulativeFraction d218BudgetCeiling]
assert!(document.dig('components', 'schemas', 'SrppReportFactDividendTopup', 'properties', 'name', 'enum').sort == d218_topup_names.sort, 'Task588 DIVIDEND_TOPUP closed fact enum must contain exactly the original seven plus D218 six identities')

# Task629: latest is a pure-read current-static revision fence; explicit runs remain immutable history.
report_read = document.dig('paths', '/api/public/srpp/report-calculations', 'get')
report_description = report_read.fetch('description')
assert!(report_description.include?('當前同owner的DB完整靜態snapshot全文') && report_description.include?('snapshot ID相同不代表內容相同'), 'Task629 latest compares the complete same-owner static snapshot, not ID alone')
assert!(report_description.include?('指定calculationRunId時僅讀該歷史immutable包') && report_description.include?('不與當前已變動snapshot比較'), 'Task629 explicit run readback preserves immutable history and scope validation')
assert!(report_read.dig('responses', '503', 'description').include?('CONTEXT_NOT_READY包含') && report_read.dig('responses', '503', 'description').include?('DB完整靜態snapshot不符'), 'Task629 current-static mismatch is a transient context-not-ready response')

# Task638: current US adds a generic third module while immutable legacy remains two.
assert!(schemas.fetch('SrppUsReportCalculations').dig('properties','modules','maxItems') == 3, 'D236美股模組上限必須為3')
assert!(schemas.fetch('SrppUsModule').fetch('oneOf').any? { |x| x['$ref'] == '#/components/schemas/SrppUsModuleZeroTargetExit' }, 'US union缺D236退出模組')
assert!(schemas.fetch('SrppReportLeg').fetch('description').include?('ZERO_TARGET_HIGH_ZONE_EXIT_D236'), 'leg缺D236策略與獨立驗證邊界說明')
assert!(schemas.fetch('SrppReportLeg').dig('properties','planId'), 'D236缺真planId欄位')
