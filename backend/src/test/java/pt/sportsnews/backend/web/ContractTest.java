package pt.sportsnews.backend.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

class ContractTest extends ApiTest {

  /** The sign-in part makes these. */
  private static final Set<String> NOT_OURS = Set.of("GET /api/v1/me", "POST /api/v1/sign-out");

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  RequestMappingHandlerMapping mappings;

  @Test
  void hasExactlyTheAddressesOfTheContract() {
    Set<String> ours = new TreeSet<>();
    mappings
        .getHandlerMethods()
        .forEach((mapping, handler) -> {
          if (handler.getBeanType() != OutsideErrorController.class) {
            for (String path : mapping.getPatternValues()) {
              mapping
                  .getMethodsCondition()
                  .getMethods()
                  .forEach(method -> ours.add(method + " " + path));
            }
          }
        });

    Set<String> wanted = Contract.operations();
    assertThat(wanted).containsAll(NOT_OURS);
    wanted.removeAll(NOT_OURS);
    assertThat(ours).isEqualTo(wanted);
  }

  @Test
  void hasExactlyTheQueryParametersOfTheContract() {
    assertThat(ArticleRequests.LIST_PARAMETERS)
        .isEqualTo(Contract.queryParameters("/api/v1/articles"));
  }

  /** Without this, a broken check would let every other test pass. */
  @Test
  void theCheckFindsWrongJson() {
    Contract.checkSchema("Website", website("\"2026-01-31T18:05:00Z\""));
    for (String wrong : List.of("\"yesterday\"", "null", "5")) {
      assertThatThrownBy(() -> Contract.checkSchema("Website", website(wrong)))
          .isInstanceOf(AssertionError.class);
    }
    assertThatThrownBy(() -> Contract.checkSchema("Website", "{}"))
        .isInstanceOf(AssertionError.class);
  }

  private static String website(String lastCheckedAt) {
    return """
    {"id": "abola", "lastCheckedAt": %s, "lastSuccessAt": null, "ok": true}
    """
        .formatted(lastCheckedAt);
  }
}
