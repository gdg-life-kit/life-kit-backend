package com.lifekit.backend;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import com.lifekit.backend.auth.service.VerificationSmsSender;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsMessageService;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties={"LIFE_KIT_TERMS_VERSION=demo","LIFE_KIT_PRIVACY_VERSION=demo",
        "spring.jpa.hibernate.ddl-auto=validate","spring.test.mockmvc.print=NONE"})
@ActiveProfiles("local")
@AutoConfigureMockMvc
@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="AB_ISOLATED",matches="true")
class FrontIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired SmsMessageService sms;
    @MockitoBean VerificationSmsSender sender;
    final JsonMapper json = JsonMapper.builder().build();
    final Map<String,String> codes = new HashMap<>();
    JsonNode call(String path, String token, Object data, int status) throws Exception {
        var method = data == null ? get("/api/v1"+path) : post("/api/v1"+path);
        if (data != null && !path.endsWith("/end")) method.contentType("application/json").content(json.writeValueAsBytes(data));
        if (token != null) method.header("Authorization","Bearer "+token);
        if (path.endsWith("/records") || path.endsWith("/end") || path.endsWith("/handovers") && data!=null)
            method.header("Idempotency-Key",UUID.randomUUID().toString());
        var response=mvc.perform(method.header("Origin","https://life-kit-front.vercel.app")).andReturn().getResponse();
        var result=json.readTree(response.getContentAsByteArray());
        assertEquals(status,response.getStatus(),path+" "+(result==null?"":result.path("code").asString("")));
        assertEquals("https://life-kit-front.vercel.app",response.getHeader("Access-Control-Allow-Origin"),path);
        return result;
    }
    String proof(String phone,String jwt,String id) throws Exception {
        var body = id==null ? Map.of("purpose","SIGNUP","phone",phone)
                : Map.of("purpose","DELEGATION_CONFIRM","phone",phone,"delegationId",id);
        String challenge=call("/auth/challenges",jwt,body,202).get("challengeId").asString();
        return call("/auth/verifications",jwt,Map.of("challengeId",challenge,"code",codes.remove(phone)),200).get("proofToken").asString();
    }
    String member(String phone) throws Exception {
        String password=UUID.randomUUID().toString();
        call("/auth/signup",null,Map.of("name","테스트","password",password,"proofToken",proof(phone,null,null),
                "termsAccepted",true,"privacyAccepted",true),201);
        String jwt=call("/auth/login",null,Map.of("phone",phone,"password",password),200).get("accessToken").asString();
        call("/me",jwt,null,200);
        return jwt;
    }
    @Test void signupToClosure() throws Exception {
        org.mockito.Mockito.doAnswer(inv->{codes.put(inv.getArgument(0),inv.getArgument(1));return null;})
                .when(sender).sendCode(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString());
        String owner=member("01000000871"), other=member("01000000872");
        String id=call("/delegations",owner,Map.of("name","대리인","phone","01000000872","relationship","FAMILY"),201)
                .get("delegationId").asString();
        String d="/delegations/"+id;
        call("/me/notifications",other,null,200);
        assertEquals("PENDING_VERIFICATION",call(d+"/decision",other,Map.of("decision","ACCEPT"),200).get("status").asString());
        call(d+"/verify",other,Map.of("proofToken",proof("01000000872",other,id)),200);
        String entry=call("/me/life-entries",owner,Map.of("category","PET","label","사료 위치","value","주방 서랍"),201)
                .get("entryId").asString();
        String task=call("/me/tasks",owner,Map.of("category","PET","title","사료 주기","assigneeName","담당자",
                "assigneePhone","01000000873","sharedEntryIds",List.of(entry),"allowDelegate",true,
                "shareEndDate",java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(3).toString()),201).get("taskId").asString();
        var allowed=call(d+"/tasks",other,null,200);
        var start=call(d+"/handovers",other,Map.of("settingsVersion",allowed.get("settingsVersion").asLong(),"taskIds",List.of(task)),201);
        var handover="/handovers/"+start.get("handoverId").asString();
        var received=new AtomicReference<String>();
        var ids=sms.dueIds(10);
        assertEquals(1,ids.size());
        sms.dispatch(ids.get(0),(attempt,t,p,link)->{
            received.set(link.forDelivery());
            return new SmsSender.Accepted(UUID.randomUUID().toString());
        });
        String link=received.get();
        assertNotNull(link);
        var guest="/guest/request";
        call(guest,link,null,200);
        call(guest+"/decision",link,Map.of("decision","ACCEPT"),200);
        assertTrue(call(guest+"/work",link,null,200).toString().contains("주방 서랍"));
        call(guest+"/records",link,Map.of("type","COMPLETE"),201);
        call("/handovers",owner,null,200);
        assertTrue(call(handover,owner,null,200).toString().contains("COMPLETED"));
        call(handover+"/end",owner,Map.of(),200); // HAND-05 요청 본문 없음
        int denied=mvc.perform(get("/api/v1"+guest).header("Authorization","Bearer "+link)).andReturn().getResponse().getStatus();
        assertTrue(Set.of(401,403,410).contains(denied));
    }
}