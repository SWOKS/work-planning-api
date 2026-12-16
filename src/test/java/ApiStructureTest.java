import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ApiStructureTest {
    @ParameterizedTest(name = "{0} — {1} операций")
    @CsvSource({"manager.yaml,10", "chief.yaml,7"})
    void checkContract(String filename, int expectedCount) throws Exception {
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        var yaml = new Yaml(new SafeConstructor(options));
        Map<String,Object> spec = yaml.load(Files.readString(Path.of(filename)));
        assertEquals("3.1.0",spec.get("openapi"));
        var ids = new HashSet<String>();
        var paths = (Map<?,?>)spec.get("paths");
        paths.forEach((path,item) -> ((Map<?,?>)item).forEach((verb,value) -> {
            if (!Set.of("get","post","put","delete","patch","head","options","trace").contains(verb))
                return;
            var operation = (Map<?,?>)value;
            String label = verb + " " + path;
            String id = assertInstanceOf(String.class,operation.get("operationId"),label);
            assertFalse(id.isBlank(),label);
            assertTrue(ids.add(id),"Повтор operationId " + id);
            var responses = (Map<?,?>)operation.get("responses");
            assertNotNull(responses,label);
            assertTrue(responses.keySet().stream().anyMatch(k -> k.toString().matches("2[0-9]{2}")),
                    "Отсутствует успешный ответ для " + label);
        }));
        assertEquals(expectedCount,ids.size());
        checkReferences(spec,spec);
    }

    private void checkReferences(Object value, Map<String,Object> spec) {
        if (value instanceof List<?> list) {
            list.forEach(v -> checkReferences(v,spec));
        } else if (value instanceof Map<?,?> object) {
            if (object.get("$ref") instanceof String ref && ref.startsWith("#/")) {
                Object current = spec;
                for (String part: ref.substring(2).split("/")) {
                    current = ((Map<?,?>)current).get(part.replace("~1","/").replace("~0","~"));
                    assertNotNull(current,"Ссылка не найдена: " + ref);
                }
            }
            object.values().forEach(v -> checkReferences(v,spec));
        }
    }
}
