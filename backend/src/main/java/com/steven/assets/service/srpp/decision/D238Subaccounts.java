package com.steven.assets.service.srpp.decision;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.math.BigDecimal;
import com.steven.assets.srpp.SrppDecimal;
import java.util.*;
import static com.steven.assets.service.srpp.decision.DecisionFacts.*;

/** Pure projection of same-snapshot broker holdings; absence never means zero. */
public final class D238Subaccounts {
    private D238Subaccounts() {}
    public static JsonNode model(String bytes) {try{return new ObjectMapper().readTree(bytes);}catch(Exception invalid){return NullNode.instance;}}
    public static boolean enabled(JsonNode model){JsonNode c=model.path("execution_policy").path("self_managed_funding_d238");return c.path("enabled").isBoolean()&&c.path("enabled").booleanValue()&&c.path("d218_stage_budget_required").isBoolean()&&!c.path("d218_stage_budget_required").booleanValue();}
    private static BigDecimal decimal(JsonNode value) {
        String text=value.isTextual()?value.textValue():value.isNumber()?SrppDecimal.format(value.decimalValue()):null;
        if(!SrppDecimal.isCanonical(text))throw new IllegalArgumentException("DECIMAL_INVALID");
        return new BigDecimal(text);
    }
    private static boolean validShareSplit(JsonNode row) {
        if (!row.has("cashShares") && !row.has("lentShares")) return true;
        JsonNode cash = row.path("cashShares"), lent = row.path("lentShares");
        return "富邦證券".equals(row.path("brokerDisplayName").asText())
                && cash.isIntegralNumber() && lent.isIntegralNumber()
                && cash.canConvertToLong() && lent.canConvertToLong()
                && cash.longValue() > 0 && cash.longValue() <= 9_999_999_999L
                && lent.longValue() > 0 && lent.longValue() <= 9_999_999_999L
                && decimal(row.path("shares")).compareTo(BigDecimal.valueOf(cash.longValue() + lent.longValue())) == 0;
    }
    public record Result(Evidence evidence,BigDecimal emergencyValue,ObjectNode source){}
    private static Result unavailable(){return new Result(new Evidence("UNAVAILABLE","SUBACCOUNT_UNVERIFIED"),null,JsonNodeFactory.instance.objectNode().put("status","UNAVAILABLE").put("reason","SUBACCOUNT_UNVERIFIED"));}
    public static Result resolve(JsonNode assets,JsonNode model){
        if(!enabled(model))return unavailable();
        JsonNode snapshot=assets.path("snapshot"),live=assets.path("liveAssets"),rows=snapshot.path("stocks"),liveRows=live.path("stocks");
        if(!snapshot.path("id").isIntegralNumber()||!snapshot.path("id").equals(live.path("snapshotId"))||!rows.isArray()||!liveRows.isArray())return unavailable();
        JsonNode roles=model.path("execution_policy").path("self_managed_funding_d238").path("subaccount_00865B_broker_roles");
        if(!"EMERGENCY".equals(roles.path("國泰證券").asText())||!"STRATEGIC".equals(roles.path("富邦證券").asText()))return unavailable();
        Map<Long,JsonNode> liveById=new HashMap<>();
        for(JsonNode row:liveRows){if(!row.path("holdingId").isIntegralNumber()||liveById.put(row.path("holdingId").longValue(),row)!=null)return unavailable();}
        Set<Long> ids=new HashSet<>();Set<String> brokers=new HashSet<>();BigDecimal emergency=BigDecimal.ZERO;ArrayNode proof=JsonNodeFactory.instance.arrayNode();
        try{for(JsonNode row:rows){
            if(!row.path("id").isIntegralNumber()||!ids.add(row.path("id").longValue()))return unavailable();
            JsonNode current=liveById.get(row.path("id").longValue());
            if(current==null||!row.path("stockCode").equals(current.path("stockCode"))||!row.path("market").equals(current.path("market"))||decimal(row.path("shares")).signum()<0||decimal(row.path("shares")).compareTo(decimal(current.path("shares")))!=0)return unavailable();
            if(!"00865B".equals(row.path("stockCode").asText())||!"台股".equals(row.path("market").asText()))continue;
            if (!validShareSplit(row)) return unavailable();
            String broker=row.path("brokerDisplayName").asText();
            if(!Set.of("國泰證券","富邦證券").contains(broker)||decimal(current.path("liveValue")).signum()<0||!"TARGET_SESSION_PRICE".equals(current.path("valuationSource").asText()))return unavailable();
            brokers.add(broker);if("國泰證券".equals(broker))emergency=emergency.add(decimal(current.path("liveValue")));
            ObjectNode p=proof.addObject();p.put("holdingId",row.path("id").longValue());p.put("broker",broker);p.set("shares",current.path("shares"));p.set("liveValue",current.path("liveValue"));
        }}catch(RuntimeException invalid){return unavailable();}
        if(!ids.equals(liveById.keySet())||brokers.size()!=2)return unavailable();
        ObjectNode source=JsonNodeFactory.instance.objectNode().put("status","PASS").put("reason","D238_BROKER_HOLDINGS_RECONCILED").put("emergencyValue",emergency);source.set("holdings",proof);source.set("snapshotId",snapshot.path("id"));
        return new Result(new Evidence("PASS","D238_BROKER_HOLDINGS_RECONCILED"),emergency,source);
    }
}
