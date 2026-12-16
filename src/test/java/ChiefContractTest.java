import io.restassured.response.Response;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import java.nio.file.*;
import java.util.*;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;
import static org.hamcrest.Matchers.*;

/** Контракт F3 v1. Автономный тест сверяет матрицу. Для HTTP нужен подготовленный стенд. */
class ChiefContractTest {
    record Endpoint(int n, String method, String path, List<Integer> statuses) {}
    static final List<Endpoint> routes = List.of(
        new Endpoint(1,"GET","/plans",List.of(200,400,401,403,503)),
        new Endpoint(2,"GET","/plans/{planId}",List.of(200,400,401,403,404,503)),
        new Endpoint(3,"POST","/plans/{planId}/approvals",List.of(201,400,401,403,404,409,503)),
        new Endpoint(4,"POST","/plans/{planId}/rejections",List.of(201,400,401,403,404,409,503)),
        new Endpoint(5,"GET","/plans/{planId}/results",List.of(200,400,401,403,404,503)),
        new Endpoint(6,"POST","/plans/{planId}/acceptances",List.of(200,202,400,401,403,409,503)),
        new Endpoint(7,"GET","/operations/{operationId}",List.of(200,400,401,403,404,503))
    );

    @Test void matchesOpenApi() throws Exception {
        var yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
        Map<String,Object> spec = yaml.load(Files.readString(Path.of("chief.yaml")));
        var actual = new TreeSet<String>();
        var planned = new TreeSet<String>();
        ((Map<?,?>)spec.get("paths")).forEach((path,item) ->
            ((Map<?,?>)item).forEach((method,operation) -> {
                var codes = (Map<?,?>)((Map<?,?>)operation).get("responses");
                for (Object code: codes.keySet())
                    actual.add(method.toString().toUpperCase(Locale.ROOT)+" "+path+" "+code);
            }));
        for (var e:routes) for (int code:e.statuses())
            planned.add(e.method()+" "+e.path()+" "+code);
        assertEquals(actual,planned);
        System.out.println("F3 OpenAPI: "+actual.size()+" combinations, no HTTP calls");
    }

    // Адаптер стенда должен независимо подготовить каждый случай по таблице отчёта.
    record Fixture(String url, String chiefToken, String workerToken, UUID operation, UUID key) {}
    interface Stand {
        Fixture reset(int endpoint, int expected, String state);
    }
    void runOnStand(Stand stand) {
        for (var e:routes) for (int code:e.statuses()) {
            List<String> states = e.n()==7 && code==200
                ? List.of("ACCEPTED","SUCCEEDED","FAILED") : List.of("BASE");
            for (String state:states) check(e,code,state,stand.reset(e.n(),code,state));
        }
    }

    void check(Endpoint e, int code, String state, Fixture f) {
        int n=e.n();
        boolean bad=code==400;
        var req=given().baseUri(f.url()).contentType("application/json");
        if (code!=401) req.auth().oauth2(code==403 ? f.workerToken() : f.chiefToken());
        String path=e.path().replace("{planId}",bad && (n==2 || n==5) ? "0":"42")
            .replace("{operationId}",bad ? "bad-uuid":f.operation().toString());
        if (n==1 && bad) req.queryParam("page",-1);
        int version=code==409 ? 2:3;
        if (n==3) req.body(Map.of("planVersion",bad ? 0:version));
        if (n==4) req.body(Map.of("planVersion",version,"reason",bad ? "":"Нет ресурсов"));
        if (n==6) {
            if (!bad) req.header("Idempotency-Key",f.key().toString());
            req.body(Map.of("resultId",51,"resultVersion",code==409 ? 3:2));
        }
        Response r=req.request(e.method(),path);
        var result=r.then().statusCode(code);
        if (code>=400) {
            result.body("code",not(emptyOrNullString()),"message",not(emptyOrNullString()));
            return;
        }
        switch(n) {
            case 1 -> result.body("items.id",contains(42),"totalElements",equalTo(1));
            case 2 -> result.body("id",equalTo(42),"departmentId",equalTo(7),"version",equalTo(3));
            case 3,4 -> {
                result.body("planId",equalTo(42),"decision",equalTo(n==3 ? "SIGNED":"REJECTED"));
                if(n==4) result.body("reason",equalTo("Нет ресурсов"));
            }
            case 5 -> result.body("planId",equalTo(42),"id",equalTo(51),"version",equalTo(2),
                                  "items",not(empty()));
            case 6,7 -> {
                UUID id=UUID.fromString(r.jsonPath().getString("operationId"));
                result.body("createdAt",notNullValue(),"updatedAt",notNullValue());
                if (code==202) {
                    result.header("Location",endsWith("/operations/"+id))
                          .body("status",equalTo("ACCEPTED"));
                    assertTrue(Integer.parseInt(r.header("Retry-After"))>=1);
                } else {
                    assertEquals(f.operation(),id);
                    String expected=n==6 ? "SUCCEEDED":state;
                    result.body("status",equalTo(expected));
                    if (expected.equals("SUCCEEDED"))
                        result.body("resourceId",greaterThan(0),"result.id",equalTo(r.jsonPath().getInt("resourceId")),
                                    "result.planId",equalTo(42));
                    if (expected.equals("FAILED"))
                        result.body("error.code",notNullValue(),"error.message",notNullValue());
                }
            }
        }
    }
}
