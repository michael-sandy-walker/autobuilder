package com.walpro.autobuilder.core.build.inject;

import com.walpro.autobuilder.core.build.BuildErrorClassifier;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

import com.walpro.autobuilder.run.build.BuildErrorKind;
/** T2-FF: the widening the code already chose is carried into the expression it could not reach -- and nothing else. */
class ExpressionTypeWitnessResolverTest {

    private static final String WIDENED = """
            package com.example.web;

            public class BookController {
                public Response<?> get(Long id) {
                    return books.find(id)
                            .map(Response::ok)
                            .orElse(Response.status(404).body(java.util.Map.of("message", "not found")));
                }
            }
            """;

    @Test
    void theAlreadyWidenedDeclaredTypeIsStatedOnTheCallThatFixedTheNarrowerOne() {
        List<String> summaries = new ArrayList<>();
        String out = ExpressionTypeWitnessResolver.witnessed(WIDENED, List.of(6), summaries);

        assertThat(out).contains("return books.find(id)\n                .<Response<?>>map(Response::ok)\n");
        assertThat(out).contains(".orElse(Response.status(404)");
        assertThat(summaries).containsExactly("get(): .map given <Response<?>>");
    }

    @Test
    void aMethodWhoseDeclaredTypeIsNotWidenedIsLeftToTheModel_theChoiceIsNotOurs() {
        String narrow = WIDENED.replace("public Response<?> get", "public Response<Book> get");
        assertThat(ExpressionTypeWitnessResolver.witnessed(narrow, List.of(6), new ArrayList<>())).isNull();
    }

    @Test
    void aWitnessAlreadyThere_orASiteThatIsNoReturnedCallChain_isUntouched() {
        String already = WIDENED.replace(".map(Response::ok)", ".<Response<?>>map(Response::ok)");
        assertThat(ExpressionTypeWitnessResolver.witnessed(already, List.of(6), new ArrayList<>())).isNull();
        assertThat(ExpressionTypeWitnessResolver.witnessed(WIDENED, List.of(2), new ArrayList<>())).isNull();
    }

    @Test
    void theConflictHasAKindOfItsOwn_afterTheMissingSymbolsItMayCascadeFrom() {
        String inference = "[ERROR] /x/BookController.java:[6,17] incompatible types: inference variable T has incompatible bounds";
        var c = BuildErrorClassifier.classify(inference);
        assertThat(c.kind()).isEqualTo(BuildErrorKind.INFERENCE_CONFLICT);
        assertThat(c.category()).isEqualTo(BuildErrorClassifier.Category.SOURCE_FIXABLE);
        String both = "[ERROR] /x/A.java:[3,5] cannot find symbol\n  symbol:   class Book\n" + inference;
        assertThat(BuildErrorClassifier.classify(both).kind()).isEqualTo(BuildErrorKind.CANNOT_FIND_SYMBOL);
    }
}
