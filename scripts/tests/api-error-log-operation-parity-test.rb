#!/usr/bin/env ruby
# frozen_string_literal: true

# Task 484.12(b)：BFF `OpenApiRouteCatalog` 送出的每一組 (operation_key, 標籤) 都必須逐字存在於 backend
# `ApiErrorLogOperationCatalog`（`require(...)` 以 source+key+apiName 比對）與 `api_error_log_operation`
# 種子列（`api_error_log` 對 (source, operation_key, operation_label) 有外鍵）。只比 key 會放過標籤錯誤，
# 讓該路由的 5xx 被 ingest 靜默丟棄，所以這裡一律比對 (key, 標籤) 整組。

require 'yaml'

Encoding.default_external = Encoding::UTF_8
Encoding.default_internal = Encoding::UTF_8

ROOT = File.expand_path('../..', __dir__)
BFF_CATALOG = File.join(ROOT, 'bff/src/main/java/com/steven/assets/bff/apierrorlogs/OpenApiRouteCatalog.java')
BACKEND_CATALOG = File.join(ROOT, 'backend/src/main/java/com/steven/assets/apierrorlog/ApiErrorLogOperationCatalog.java')
CHANGELOG_MASTER = File.join(ROOT, 'backend/src/main/resources/db/changelog/db.changelog-master.yaml')
OPENAPI_CONTRACTS = %w[docker-external-api.yaml ai-flow-observation-api.yaml]
                    .map { |name| File.join(ROOT, 'docs/openapi', name) }
RESOURCES = File.join(ROOT, 'backend/src/main/resources')

def assert!(condition, message)
  return if condition

  warn "FAIL: #{message}"
  exit 1
end

# Task 497 的兩條唯讀投影有 BFF 身分，但沒有 error ingest 的操作或種子。
# 只有精確的這兩組可免種子，不能跳過其他同屬 isReadOnlyReport 的既有目錄核對。
identity_only = [
  {route: 'GET /api/public/srpp/order-plan', key: 'OPEN_SRPP_ORDER_PLAN', label: 'SRPP fail-closed 決策投影'},
  {route: 'GET /api/public/srpp/symbol-rule-facts', key: 'OPEN_SRPP_SYMBOL_RULE_FACTS', label: 'SRPP 凍結逐檔規則事實'}
]
batch = {route: 'GET /api/public/trading-radar/details', key: 'OPEN_TRADING_RADAR_DETAILS', label: '台股批次交易雷達'}

def java_source(path)
  File.read(path).gsub(%r{/\*.*?\*/|//[^\n]*}m, '')
end

catalog_source = java_source(BFF_CATALOG)
bff = catalog_source.scan(/Map\.entry\("([A-Z]+ [^"]+)",\s*new Operation\("([A-Z0-9_]+)",\s*"([^"]+)"\)\)/)
                    .map { |route, key, label| {route: route, key: key, label: label} }
assert!(!bff.empty? && bff.length == catalog_source.scan(/Map\.entry\s*\(/).length,
        'BFF OpenApiRouteCatalog route 解析不完整')
assert!(bff.map { |op| op[:key] }.uniq.length == bff.length, 'BFF OpenApiRouteCatalog operation key 重複')
assert!(bff.map { |op| op[:route] }.uniq.length == bff.length, 'BFF OpenApiRouteCatalog route 重複')

# BFF 路由集合須等於兩份 OpenAPI 契約的 method/path 聯集（Task 699）；少列會讓該路由的 5xx 無紀錄。
contract_routes = OPENAPI_CONTRACTS.flat_map do |contract|
  YAML.safe_load(File.read(contract), aliases: true).fetch('paths').flat_map do |path, item|
    (item.keys & %w[get put post delete options head patch trace]).map { |method| "#{method.upcase} #{path}" }
  end
end
assert!(contract_routes.uniq.length == contract_routes.length, 'OpenAPI 契約 method/path 重複')
missing = contract_routes - bff.map { |op| op[:route] }
assert!(missing.empty?, "BFF OpenApiRouteCatalog 缺 OpenAPI 路由：#{missing.join('、')}")
extra = bff.map { |op| op[:route] } - contract_routes
assert!(extra.empty?, "BFF OpenApiRouteCatalog 多出 OpenAPI 沒有的路由：#{extra.join('、')}")

(identity_only + [batch]).each do |op|
  assert!(bff.include?(op), "BFF 缺少精確操作 #{op}")
end

# 限定 GET 及完整 path，並確認兩個 capture 入口在查找 operation 前就返回。
read_only = catalog_source[/boolean\s+isReadOnlyReport\([^)]*\)\s*\{\s*return\s+"GET"\.equals\(method\)\s*&&\s*Set\.of\(([^)]*)\)\.contains\(path\);\s*\}/, 1]
assert!(read_only, '無法核對 isReadOnlyReport 的 GET 精確路徑')
paths = read_only.split(',').map(&:strip)
identity_only.each do |op|
  assert!(paths.include?(op[:route].delete_prefix('GET ').inspect), "#{op[:key]} 未列入 isReadOnlyReport")
end
assert!(!paths.include?(batch[:route].delete_prefix('GET ').inspect), '批次雷達不得跳過錯誤紀錄')
request = 'exchange.getRequest()'
{
  'PublicApiErrorCaptureWebFilter' => ["#{request}.getMethod().name(),#{request}.getPath().value()", 'returnchain.filter(exchange);'],
  'NginxGatewayFailureLogTailer' => ['method,path', 'returnnull;']
}.each do |name, (arguments, early_return)|
  source = java_source(File.join(File.dirname(BFF_CATALOG), "#{name}.java")).gsub(/\s+/, '')
  guard = "if(OpenApiRouteCatalog.isReadOnlyReport(#{arguments})||OpenApiRouteCatalog.isObservationIngress(#{arguments}))#{early_return}"
  before_lookup, lookup, = source.partition('OpenApiRouteCatalog.ROUTES.get(')
  assert!(!lookup.empty? && before_lookup.include?(guard), "#{name} 未在 capture 前排除唯讀投影")
end

backend = java_source(BACKEND_CATALOG)
              .scan(/new Operation\((OPEN_API|FUBON_API),\s*"([A-Z0-9_]+)",\s*"([^"]+)",\s*"([^"]*)",\s*(\d+)\)/)
              .map { |source, key, label, url, order| {source: source, key: key, label: label, url: url, order: order.to_i} }
assert!(!backend.empty?, 'backend ApiErrorLogOperationCatalog 解析不到任何 operation')
open_operations = backend.select { |op| op[:source] == 'OPEN_API' }
backend_open = open_operations.to_h { |op| [op[:key], op] }
assert!(backend_open.length == open_operations.length, 'backend OPEN_API operation key 重複')

# master changelog 依序 include；`ON CONFLICT DO NOTHING` 讓先插入的列勝出，所以同 key 取第一次出現的值。
seeds = {}
File.read(CHANGELOG_MASTER).scan(%r{^\s*file:\s*(db/changelog/changes/\S+\.sql)}).flatten.each do |relative|
  sql = File.read(File.join(RESOURCES, relative))
  sql = sql.gsub(%r{/\*.*?\*/|--[^\n]*}m, '')
  next unless sql.include?('api_error_log_operation')

  sql.scan(/\(\s*'(OPEN_API|FUBON_API)'\s*,\s*'([A-Z0-9_]+)'\s*,\s*'([^']+)'\s*,\s*(\d+)\s*\)/) do |source, key, label, order|
    seeds[[source, key]] ||= {label: label, order: order.to_i}
  end
end

identity_only.each do |op|
  assert!(!backend_open.key?(op[:key]) && !seeds.key?(['OPEN_API', op[:key]]),
          "#{op[:key]} 只應保留 BFF 路由身分")
end
assert!(backend_open.dig(batch[:key], :order) == 95, '批次雷達缺 backend 操作或排序非 95')

(bff - identity_only).each do |op|
  catalog = backend_open[op[:key]]
  assert!(catalog, "backend ApiErrorLogOperationCatalog 缺 OPEN_API #{op[:key]}（BFF route #{op[:route]}）")
  assert!(catalog[:label] == op[:label],
          "#{op[:key]} 標籤不一致：BFF「#{op[:label]}」對 backend「#{catalog[:label]}」")
  assert!(catalog[:url] == op[:route], "#{op[:key]} 路由不一致：BFF #{op[:route]} 對 backend #{catalog[:url]}")
  seed = seeds[['OPEN_API', op[:key]]]
  assert!(seed, "api_error_log_operation 種子缺 OPEN_API #{op[:key]}")
  assert!(seed[:label] == op[:label] && seed[:order] == catalog[:order],
          "#{op[:key]} 種子列（#{seed[:label]}, #{seed[:order]}）與 catalog（#{catalog[:label]}, #{catalog[:order]}）不一致")
end

puts "PASS: BFF #{bff.length} 組操作中，#{bff.length - identity_only.length} 組符合 backend 與種子，兩條唯讀投影均排除錯誤寫入"
