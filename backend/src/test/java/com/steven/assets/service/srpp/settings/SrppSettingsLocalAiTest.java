package com.steven.assets.service.srpp.settings;

import com.fasterxml.jackson.databind.node.*;
import com.steven.assets.dto.SrppSettingsDto.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.*;

/** Real HTTP verifies the isolated bridge contract, receipts and fail-closed selection boundary. */
class SrppSettingsLocalAiTest {
    @TempDir Path temp;
    HttpServer server;SrppSettingsLocalAi ai;Path token;
    final String revision="f".repeat(64);
    final AtomicInteger requests=new AtomicInteger(),capabilityReads=new AtomicInteger(),interpretations=new AtomicInteger();
    final AtomicReference<String> reply=new AtomicReference<>(),received=new AtomicReference<>(),receivedPath=new AtomicReference<>();
    int status=200;ObjectNode caps;
    final AiSelection choice=new AiSelection("ollama","gemma4:31b",null,"f".repeat(64));
    @BeforeEach void setup()throws Exception {
        token=temp.resolve("bridge.token");Files.writeString(token,"a".repeat(48));
        caps=JsonNodeFactory.instance.objectNode().put("schemaVersion",1).put("catalogRevision",revision);
        ObjectNode tool=caps.putArray("tools").addObject().put("id","ollama").put("label","Ollama").put("adapter","ollama")
                .put("billingMode","LOCAL").put("available",true).putNull("code").put("modelSource","RUNTIME");
        tool.putArray("models").addObject().put("id","gemma4:31b").put("label","Gemma 4").putNull("defaultEffort").putArray("efforts");
        reply.set(SettingsCanonicalJson.canonical(SettingsCanonicalJson.tree(new AiResult("依已計算結果解讀。",receipt("SUCCEEDED",null)))));
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            requests.incrementAndGet();String response;
            if(!("Bearer "+"a".repeat(48)).equals(exchange.getRequestHeaders().getFirst("Authorization")))throw new AssertionError("token missing");
            if(exchange.getRequestURI().getPath().equals("/capabilities")){capabilityReads.incrementAndGet();response=caps.toString();}
            else {interpretations.incrementAndGet();receivedPath.set(exchange.getRequestURI().getPath());received.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));response=reply.get();}
            byte[] bytes=response.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(exchange.getRequestURI().getPath().equals("/capabilities")?200:status,bytes.length);
            exchange.getResponseBody().write(bytes);exchange.close();
        });server.start();ai=new SrppSettingsLocalAi(URI.create("http://127.0.0.1:"+server.getAddress().getPort()),token);
    }
    @AfterEach void stop(){server.stop(0);}
    AiExecution receipt(String status,String code){return new AiExecution("ollama","gemma4:31b",null,"gemma4:31b","PROVIDER_REPORTED","LOCAL","1","2026-11-15T01:00:00Z","2026-11-15T01:00:01Z",status,code);}
    ObjectNode result(){return JsonNodeFactory.instance.objectNode().put("calculated","123.45");}
    @Test void productionComponentIsConstructibleWithItsInjectedTokenPath() {
        try(var context=new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("test",java.util.Map.of("srpp.settings.ai-token-file",token.toString())));
            context.register(SrppSettingsLocalAi.class);context.refresh();
            assertThat(context.getBean(SrppSettingsAiPort.class)).isInstanceOf(SrppSettingsLocalAi.class);
        }
    }
    @Test void validSelectionAndReceiptCrossActualHttpWithoutMutatingNumbers() {
        assertThat(ai.capabilities().tools()).hasSize(1);ai.validateSelection(choice);
        ObjectNode frozen=result();String before=frozen.toString();AiResult response=ai.interpret(frozen,choice);
        assertThat(response.text()).contains("解讀");assertThat(response.execution().actualModel()).isEqualTo("gemma4:31b");
        assertThat(frozen.toString()).isEqualTo(before);assertThat(interpretations.get()).isEqualTo(1);
        var body=SettingsCanonicalJson.parse(received.get());assertThat(body.size()).isEqualTo(2);
        assertThat(body.path("selection")).isEqualTo(SettingsCanonicalJson.tree(choice));assertThat(body.path("result")).isEqualTo(frozen);
    }
    @Test void marketAnalysisUsesDedicatedEndpointAndValidatesReceipt() {
        ai.capabilities();
        ObjectNode market=JsonNodeFactory.instance.objectNode().put("analysisDate","2026-08-14");
        AiResult response=ai.analyzeMarket(market,choice);
        assertThat(response.execution().actualModel()).isEqualTo("gemma4:31b");
        assertThat(receivedPath.get()).isEqualTo("/market-analysis");
        var body=SettingsCanonicalJson.parse(received.get());
        assertThat(body.size()).isEqualTo(2);
        assertThat(body.path("market")).isEqualTo(market);
        assertThat(body.path("selection")).isEqualTo(SettingsCanonicalJson.tree(choice));
        ObjectNode bad=(ObjectNode) SettingsCanonicalJson.tree(new AiResult("文字",receipt("SUCCEEDED",null)));
        ((ObjectNode)bad.path("execution")).put("requestedModel","wrong");reply.set(bad.toString());
        assertThatThrownBy(()->ai.analyzeMarket(market,choice)).isInstanceOf(SrppSettingsAiFailure.class);
    }
    @Test void selectionAndInterpretationNeverRefreshCatalogUnlessExplicitlyRequested() {
        assertThat(requests.get()).isZero();
        assertThatThrownBy(()->ai.validateSelection(choice)).isInstanceOf(SrppSettingsProblem.class)
                .satisfies(e->{assertThat(((SrppSettingsProblem)e).status()).isEqualTo(409);assertThat(((SrppSettingsProblem)e).code()).isEqualTo("AI_CATALOG_STALE");});
        assertThatThrownBy(()->ai.interpret(result(),choice)).isInstanceOf(SrppSettingsAiFailure.class)
                .satisfies(e->assertThat(((SrppSettingsAiFailure)e).code()).isEqualTo("AI_CATALOG_STALE"));
        assertThat(requests.get()).isZero();
        ai.capabilities();assertThat(capabilityReads.get()).isEqualTo(1);
        // Even a changed host catalog cannot cause an implicit cross-provider capability probe.
        caps.put("catalogRevision","e".repeat(64));
        ai.validateSelection(choice);assertThat(ai.interpret(result(),choice).execution().status()).isEqualTo("SUCCEEDED");
        assertThat(capabilityReads.get()).isEqualTo(1);assertThat(interpretations.get()).isEqualTo(1);
        ai.capabilities();assertThat(capabilityReads.get()).isEqualTo(2);
        assertThatThrownBy(()->ai.validateSelection(choice)).isInstanceOf(SrppSettingsProblem.class)
                .satisfies(e->assertThat(((SrppSettingsProblem)e).code()).isEqualTo("AI_CATALOG_STALE"));
        assertThatThrownBy(()->ai.interpret(result(),choice)).isInstanceOf(SrppSettingsAiFailure.class)
                .satisfies(e->assertThat(((SrppSettingsAiFailure)e).code()).isEqualTo("AI_CATALOG_STALE"));
        assertThat(capabilityReads.get()).isEqualTo(2);assertThat(interpretations.get()).isEqualTo(1);
    }
    @Test void failedExplicitRefreshClearsThePreviousCatalogWithoutAnyAutomaticRecoveryProbe() {
        ai.capabilities();assertThat(capabilityReads.get()).isEqualTo(1);
        caps.put("extra","invalid host schema");assertThat(ai.capabilities().tools()).isEmpty();
        assertThat(capabilityReads.get()).isEqualTo(2);
        assertThatThrownBy(()->ai.validateSelection(choice)).isInstanceOf(SrppSettingsProblem.class)
                .satisfies(e->assertThat(((SrppSettingsProblem)e).code()).isEqualTo("AI_CATALOG_STALE"));
        assertThatThrownBy(()->ai.interpret(result(),choice)).isInstanceOf(SrppSettingsAiFailure.class)
                .satisfies(e->assertThat(((SrppSettingsAiFailure)e).code()).isEqualTo("AI_CATALOG_STALE"));
        assertThat(capabilityReads.get()).isEqualTo(2);assertThat(interpretations.get()).isZero();
        caps.remove("extra");ai.capabilities();ai.validateSelection(choice);assertThat(capabilityReads.get()).isEqualTo(3);
    }
    @Test void returnedCatalogIsImmutableThroughEveryNestedList() {
        AiCapabilities loaded=ai.capabilities();
        assertThatThrownBy(()->loaded.tools().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(()->loaded.tools().get(0).models().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(()->loaded.tools().get(0).models().get(0).efforts().add("invented")).isInstanceOf(UnsupportedOperationException.class);
        ai.validateSelection(choice);assertThat(capabilityReads.get()).isEqualTo(1);
    }
    @Test void limitedClaudeKeepsCodexAndOllamaAvailableAndDoesNotSubmitAnInterpretation() {
        ObjectNode codex=((ArrayNode)caps.path("tools")).addObject().put("id","codex").put("label","Codex CLI")
                .put("adapter","codex_cli").put("billingMode","SUBSCRIPTION").put("available",true).putNull("code").put("modelSource","RUNTIME");
        codex.putArray("models").addObject().put("id","gpt-6-luna").put("label","GPT-6 Luna").put("defaultEffort","low").putArray("efforts").add("low");
        ObjectNode claude=((ArrayNode)caps.path("tools")).addObject().put("id","claude").put("label","Claude CLI")
                .put("adapter","claude_cli").put("billingMode","SUBSCRIPTION").put("available",false).put("code","AI_RATE_LIMITED").put("modelSource","RUNTIME");
        claude.putArray("models");
        AiCapabilities loaded=ai.capabilities();assertThat(loaded.tools()).hasSize(3);
        assertThat(loaded.tools().get(0).available()).isTrue();assertThat(loaded.tools().get(1).available()).isTrue();assertThat(loaded.tools().get(2).code()).isEqualTo("AI_RATE_LIMITED");
        ai.validateSelection(choice);ai.validateSelection(new AiSelection("codex","gpt-6-luna","low",revision));
        assertThatThrownBy(()->ai.validateSelection(new AiSelection("claude","claude-sonnet-5-5","low",revision)))
                .isInstanceOf(SrppSettingsProblem.class).satisfies(e->{assertThat(((SrppSettingsProblem)e).status()).isEqualTo(409);assertThat(((SrppSettingsProblem)e).code()).isEqualTo("AI_RATE_LIMITED");});
        assertThat(capabilityReads.get()).isEqualTo(1);assertThat(interpretations.get()).isZero();
    }
    @Test void selectedWorkerRateLimitPreservesNamedFailureWithoutRetryOrCapabilityProbe() {
        ai.capabilities();status=429;
        ObjectNode error=JsonNodeFactory.instance.objectNode().put("code","AI_RATE_LIMITED").put("message","opaque provider output").putNull("execution");reply.set(error.toString());
        assertThatThrownBy(()->ai.interpret(result(),choice)).isInstanceOf(SrppSettingsAiFailure.class)
                .satisfies(e->{SrppSettingsAiFailure failure=(SrppSettingsAiFailure)e;assertThat(failure.code()).isEqualTo("AI_RATE_LIMITED");assertThat(failure.execution()).isNull();assertThat(failure.getMessage()).doesNotContain("opaque");});
        error.set("execution",SettingsCanonicalJson.tree(receipt("FAILED","AI_RATE_LIMITED")));reply.set(error.toString());
        assertThatThrownBy(()->ai.interpret(result(),choice)).isInstanceOf(SrppSettingsAiFailure.class)
                .satisfies(e->{assertThat(((SrppSettingsAiFailure)e).code()).isEqualTo("AI_RATE_LIMITED");assertThat(((SrppSettingsAiFailure)e).execution().status()).isEqualTo("FAILED");});
        assertThat(capabilityReads.get()).isEqualTo(1);assertThat(interpretations.get()).isEqualTo(2);
    }
    @Test void staleUnknownUnsupportedEffortAndBillingBlockNeverSubmitModelRequest() {
        ai.capabilities();
        assertThatThrownBy(()->ai.validateSelection(new AiSelection("ollama","gemma4:31b",null,"e".repeat(64))))
                .isInstanceOf(SrppSettingsProblem.class).satisfies(e->assertThat(((SrppSettingsProblem)e).code()).isEqualTo("AI_CATALOG_STALE"));
        for(AiSelection invalid:java.util.List.of(new AiSelection("missing","gemma4:31b",null,revision),
                new AiSelection("ollama","cloud-model",null,revision),new AiSelection("ollama","gemma4:31b","high",revision)))
            assertThatThrownBy(()->ai.validateSelection(invalid)).isInstanceOf(SrppSettingsProblem.class);
        ((ObjectNode)caps.path("tools").get(0)).put("available",false).put("code","AI_EXTRA_USAGE_ENABLED");
        ai.capabilities();
        assertThatThrownBy(()->ai.validateSelection(choice)).isInstanceOf(SrppSettingsProblem.class)
                .satisfies(e->assertThat(((SrppSettingsProblem)e).code()).isEqualTo("AI_EXTRA_USAGE_ENABLED"));
        assertThat(interpretations.get()).isZero();
    }
    @Test void codexAuthenticationProblemsKeepOtherToolsAvailableAndDoNotBecomeBillingErrors() {
        ObjectNode codex=((ArrayNode)caps.path("tools")).addObject().put("id","codex").put("label","Codex CLI")
                .put("adapter","codex_cli").put("billingMode","SUBSCRIPTION").put("available",false)
                .put("code","AI_AUTH_REQUIRED").put("modelSource","CACHE");
        codex.putArray("models").addObject().put("id","gpt-6-luna").put("label","GPT-6 Luna").put("defaultEffort","low").putArray("efforts").add("low");
        AiSelection requested=new AiSelection("codex","gpt-6-luna","low",revision);
        for(String code:java.util.List.of("AI_AUTH_REQUIRED","AI_AUTH_EXPIRED","AI_AUTH_IN_PROGRESS","AI_BILLING_UNVERIFIED")) {
            codex.put("code",code);
            AiCapabilities available=ai.capabilities();assertThat(available.tools()).hasSize(2);
            assertThat(available.tools().get(0).available()).isTrue();assertThat(available.tools().get(1).code()).isEqualTo(code);
            assertThatThrownBy(()->ai.validateSelection(requested)).isInstanceOf(SrppSettingsProblem.class)
                    .satisfies(e->{SrppSettingsProblem problem=(SrppSettingsProblem)e;assertThat(problem.status()).isEqualTo(409);assertThat(problem.code()).isEqualTo(code);});
            assertThatCode(()->ai.validateSelection(choice)).doesNotThrowAnyException();
        }
        assertThat(interpretations.get()).isZero();
    }
    @Test void freshAuthenticationFailureBeforeProviderExecutionStaysNamedWithoutReceiptOrFallback() {
        ai.capabilities();status=401;
        for(String code:java.util.List.of("AI_AUTH_REQUIRED","AI_AUTH_EXPIRED","AI_AUTH_IN_PROGRESS")) {
            ObjectNode error=JsonNodeFactory.instance.objectNode().put("code",code).put("message","raw provider error must not be exposed").putNull("execution");
            reply.set(error.toString());int before=interpretations.get();
            assertThatThrownBy(()->ai.interpret(result(),choice)).isInstanceOf(SrppSettingsAiFailure.class)
                    .satisfies(e->{SrppSettingsAiFailure failed=(SrppSettingsAiFailure)e;assertThat(failed.code()).isEqualTo(code);assertThat(failed.execution()).isNull();assertThat(failed.getMessage()).doesNotContain("raw provider");});
            assertThat(interpretations.get()).isEqualTo(before+1);
        }
    }
    @Test void expiredCodexAuthenticationReceiptCrossesHttpOnlyWhenRequestedIdentityMatches() {
        ObjectNode tool=(ObjectNode)caps.path("tools").get(0);tool.put("id","codex").put("label","Codex CLI")
                .put("adapter","codex_cli").put("billingMode","SUBSCRIPTION");
        ObjectNode model=(ObjectNode)tool.path("models").get(0);model.put("id","gpt-6-luna").put("label","GPT-6 Luna")
                .put("defaultEffort","low");((ArrayNode)model.path("efforts")).add("low");
        AiSelection requested=new AiSelection("codex","gpt-6-luna","low",revision);
        AiExecution failedReceipt=new AiExecution("codex","gpt-6-luna","low",null,"REQUESTED_ONLY","SUBSCRIPTION","1",
                "2026-11-15T01:00:00Z","2026-11-15T01:00:01Z","FAILED","AI_AUTH_EXPIRED");
        ai.capabilities();
        status=401;ObjectNode error=JsonNodeFactory.instance.objectNode().put("code","AI_AUTH_EXPIRED").put("message","請重新登入");
        error.set("execution",SettingsCanonicalJson.tree(failedReceipt));reply.set(error.toString());
        assertThatThrownBy(()->ai.interpret(result(),requested)).isInstanceOf(SrppSettingsAiFailure.class)
                .satisfies(e->{SrppSettingsAiFailure failed=(SrppSettingsAiFailure)e;assertThat(failed.code()).isEqualTo("AI_AUTH_EXPIRED");assertThat(failed.execution()).isEqualTo(failedReceipt);});
        ((ObjectNode)error.path("execution")).put("requestedModel","wrong-model");reply.set(error.toString());
        assertThatThrownBy(()->ai.interpret(result(),requested)).isInstanceOf(SrppSettingsAiFailure.class)
                .satisfies(e->assertThat(((SrppSettingsAiFailure)e).code()).isEqualTo("AI_EXECUTION_FAILED"));
        assertThat(interpretations.get()).isEqualTo(2);
    }
    @Test void effortCannotBeOmittedForAnEffortCapableModel() {
        ObjectNode model=(ObjectNode)caps.at("/tools/0/models/0");model.put("defaultEffort","high");((ArrayNode)model.path("efforts")).add("high");
        ai.capabilities();
        assertThatThrownBy(()->ai.validateSelection(choice)).isInstanceOf(SrppSettingsProblem.class);
        assertThatCode(()->ai.validateSelection(new AiSelection("ollama","gemma4:31b","high",revision))).doesNotThrowAnyException();
        assertThat(interpretations.get()).isZero();
    }
    @Test void missingTokenAndMalformedCapabilitiesDisableWithoutLeakingOrFallingBack()throws Exception {
        Files.delete(token);assertThat(ai.capabilities().tools()).isEmpty();assertThat(requests.get()).isZero();
        assertThatThrownBy(()->ai.validateSelection(choice)).isInstanceOf(SrppSettingsProblem.class);assertThat(requests.get()).isZero();
        Files.writeString(token,"a".repeat(48));caps.put("extra","not allowed");assertThat(ai.capabilities().tools()).isEmpty();assertThat(interpretations.get()).isZero();
    }
    @Test void failureReceiptIsSanitizedAndNoAlternativeModelIsInvoked() {
        ai.capabilities();status=409;ObjectNode error=JsonNodeFactory.instance.objectNode().put("code","AI_EXTRA_USAGE_ENABLED").put("message","unsafe raw provider output");
        error.set("execution",SettingsCanonicalJson.tree(receipt("FAILED","AI_EXTRA_USAGE_ENABLED")));reply.set(error.toString());
        assertThatThrownBy(()->ai.interpret(result(),choice)).isInstanceOf(SrppSettingsAiFailure.class)
                .satisfies(e->{SrppSettingsAiFailure failed=(SrppSettingsAiFailure)e;assertThat(failed.code()).isEqualTo("AI_EXTRA_USAGE_ENABLED");assertThat(failed.execution().status()).isEqualTo("FAILED");assertThat(failed.getMessage()).doesNotContain("unsafe");});
        assertThat(interpretations.get()).isEqualTo(1);
    }
    @Test void forbiddenToolUseFailureRemainsNamedAndNeverRetries() {
        ai.capabilities();status=409;ObjectNode error=JsonNodeFactory.instance.objectNode().put("code","AI_TOOL_USE_FORBIDDEN").put("message","工具呼叫已拒絕");
        error.set("execution",SettingsCanonicalJson.tree(receipt("FAILED","AI_TOOL_USE_FORBIDDEN")));reply.set(error.toString());
        assertThatThrownBy(()->ai.interpret(result(),choice)).isInstanceOf(SrppSettingsAiFailure.class)
                .satisfies(e->assertThat(((SrppSettingsAiFailure)e).code()).isEqualTo("AI_TOOL_USE_FORBIDDEN"));
        assertThat(interpretations.get()).isEqualTo(1);
    }
    @Test void responseReceiptCannotChangeRequestedIdentityBillingOrClaimUnreportedModel() {
        ai.capabilities();String valid=reply.get();
        for(String field:java.util.List.of("requestedModel","toolId","billingMode","requestedEffort","modelEvidence","startedAt")) {
            ObjectNode modified=(ObjectNode)SettingsCanonicalJson.parse(valid);((ObjectNode)modified.path("execution")).put(field,"wrong");reply.set(modified.toString());
            assertThatThrownBy(()->ai.interpret(result(),choice)).as(field).isInstanceOf(SrppSettingsAiFailure.class)
                    .satisfies(e->assertThat(((SrppSettingsAiFailure)e).code()).isEqualTo("AI_EXECUTION_FAILED"));
        }
    }
    @Test void responseBodyHasAnEnforcedSizeLimit() {
        ai.capabilities();reply.set(" ".repeat(2*1024*1024+1));assertThatThrownBy(()->ai.interpret(result(),choice)).isInstanceOf(SrppSettingsAiFailure.class);
        assertThat(interpretations.get()).isEqualTo(1);
    }
    @Test void selectionRequiresExactFourKeysAndRealStringTypes() {
        ObjectNode raw=(ObjectNode)SettingsCanonicalJson.tree(choice);
        assertThat(SettingsAiSelection.parse(raw)).isEqualTo(choice);
        for(String field:java.util.List.of("toolId","model","effort","catalogRevision")) {
            ObjectNode missing=raw.deepCopy();missing.remove(field);assertThatThrownBy(()->SettingsAiSelection.parse(missing)).isInstanceOf(SrppSettingsProblem.class);
            ObjectNode typed=raw.deepCopy();typed.put(field,7);assertThatThrownBy(()->SettingsAiSelection.parse(typed)).isInstanceOf(SrppSettingsProblem.class);
        }
        raw.put("command","anything");assertThatThrownBy(()->SettingsAiSelection.parse(raw)).isInstanceOf(SrppSettingsProblem.class);
    }
}
