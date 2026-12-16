import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;

@TestMethodOrder(MethodOrderer.Random.class)
class StudentIT {
    private Process server;
    private int port;
    private final ObjectMapper json = new ObjectMapper();
    record Student(Integer id, String name, List<Integer> marks) {}
    private final Student anna = new Student(17, "Анна", List.of(4,5));

    @BeforeEach void start(TestInfo info) throws Exception {
        Path jar = Path.of(System.getProperty("app", "service/RestApp.jar")).toAbsolutePath();
        assertTrue(Files.isRegularFile(jar), "Не найден файл " + jar);
        System.out.println("\n" + info.getDisplayName() + "  " + jar.getFileName());
        var host = InetAddress.getByName("127.0.0.1");
        try (var socket = new ServerSocket(0,1,host)) { port = socket.getLocalPort(); }
        String java = Path.of(System.getProperty("java.home"),"bin","java").toString();
        server = new ProcessBuilder(java,"-Xmx192m","-jar",jar.getFileName().toString(),
                "--server.address=127.0.0.1","--server.port="+port)
                .directory(jar.getParent().toFile()).redirectErrorStream(true)
                .redirectOutput(Path.of("target","service-"+port+".log").toFile()).start();
        for (int i=0; i<300 && server.isAlive(); i++) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(host,port),200);
                return;
            } catch (java.io.IOException e) { Thread.sleep(100); }
        }
        fail("Проверьте target/service-"+port+".log и папку lib");
    }

    @AfterEach void stop() throws Exception {
        if (server != null) {
            server.destroy();
            if (!server.waitFor(3,TimeUnit.SECONDS)) server.destroyForcibly().waitFor();
        }
    }

    private RequestSpecification api() {
        return given().baseUri("http://127.0.0.1").port(port).contentType("application/json");
    }
    private Response expect(Response r, int code) {
        System.out.println("HTTP " + r.statusCode() + " " + r.asString());
        r.then().statusCode(code);
        return r;
    }
    private Response post(Object body, int code) {
        System.out.println("POST /student " + body);
        return expect(api().body(body).post("/student"),code);
    }
    private Response get(int id, int code) {
        System.out.println("GET /student/" + id);
        return expect(api().get("/student/{id}", id),code);
    }
    private void check(Student s) throws Exception {
        assertEquals(s, json.readValue(get(s.id(),200).asString(), Student.class));
    }
    private int autoId(String name) throws Exception {
        var node = json.readTree(post(new Student(null,name,List.of(5)),201).asString());
        var id = node.isObject() ? node.path("id") : node;
        assertTrue(id.isIntegralNumber() && id.canConvertToInt());
        return id.intValue();
    }

    @Test void P01_create() throws Exception {
        assertEquals("",post(anna,201).asString());
        check(anna);
    }
    @Test void P02_update() throws Exception {
        post(anna,201);
        var changed = new Student(17,"Олег",List.of(3));
        assertEquals("",post(changed,201).asString());
        check(changed);
    }
    @Test void P03_generatedId() throws Exception {
        int id = autoId("Ева");
        check(new Student(id,"Ева",List.of(5)));
    }
    @Test void P04_nullName() { post(new Student(17,null,List.of(5)),400); }
    @Test void P05_missingName() { post(Map.of("id",9,"marks",List.of(5)),400); }
    @Test void P06_uniqueIds() throws Exception { assertNotEquals(autoId("Ева"),autoId("Ян")); }
    @Test void P07_nullMarks() throws Exception {
        post(new Student(17,"Анна",null),201);
        check(new Student(17,"Анна",List.of()));
    }
    @Test void P08_emptyMarks() throws Exception {
        var s = new Student(17,"Анна",List.of());
        post(s,201);
        check(s);
    }
    @Test void P09_invalidMark() { post(Map.of("id",1,"name","Ира","marks",List.of("abc")),400); }
    @Test void P10_invalidId() { post(Map.of("id","abc","name","Ира","marks",List.of(5)),400); }
    @Test void G01_findById() throws Exception {
        post(anna,201);
        post(new Student(18,"Ира",List.of(2)),201);
        check(anna);
    }
    @Test void G02_emptyDatabase() { get(999,404); }
    @Test void G03_missingInNonemptyDatabase() {
        post(anna,201);
        assertFalse(get(999,404).asString().contains("Анна"), "В ответ попала другая запись");
    }
    @Test void D01_delete() {
        post(anna,201);
        System.out.println("DELETE /student/17");
        expect(api().delete("/student/17"),200);
        get(17,404);
    }
    @Test void D02_missing() {
        System.out.println("DELETE /student/999");
        expect(api().delete("/student/999"),404);
    }

    private void top(List<Student> rows, Student... winners) throws Exception {
        for (Student s: rows) post(s,201);
        System.out.println("GET /topStudent");
        String body = expect(api().get("/topStudent"),200).asString();
        if (winners.length == 0) { assertEquals("",body); return; }
        JsonNode node = json.readTree(body);
        var actual = new ArrayList<Student>();
        if (node.isArray()) {
            for (var item:node) actual.add(json.treeToValue(item, Student.class));
        } else actual.add(json.treeToValue(node, Student.class));
        assertEquals(winners.length,actual.size());
        assertEquals(Set.of(winners),new HashSet<>(actual));
    }
    private Student a(Integer... marks) { return new Student(1,"Ира",List.of(marks)); }
    private Student b(Integer... marks) { return new Student(2,"Олег",List.of(marks)); }
    @Test void T01_empty() throws Exception { top(List.of()); }
    @Test void T02_noMarks() throws Exception { top(List.of(a(),b())); }
    @Test void T03_mean() throws Exception { top(List.of(a(4,4,4),b(4,5)),b(4,5)); }
    @Test void T04_count() throws Exception { top(List.of(a(4),b(3,5)),b(3,5)); }
    @Test void T05_tie() throws Exception {
        top(List.of(a(3,5),b(4,4),new Student(3,"Ян",List.of(2))),a(3,5),b(4,4));
    }
    @Test void T06_mixed() throws Exception { top(List.of(a(),b(5)),b(5)); }
}
