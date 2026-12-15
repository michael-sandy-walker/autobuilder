package com.walpro.autobuilder.core.propose;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** T4-FC: the digest's text forms read as the measured script printed them (Python's json.dumps, repr, str). */
class PyTextTest {

    @Test
    void jsonIsPrintedAsPythonPrintsIt() throws Exception {
        var n = new ObjectMapper().readTree("{\"a\": \"it's \\\"x\\\" \\u2014 ok\\n\", \"b\": [1, 0.95, true, null], \"c\": {}, \"d\": 1e-05, \"e\": 1.0}");
        assertThat(PyText.json(n)).isEqualTo("{\"a\": \"it's \\\"x\\\" \\u2014 ok\\n\", \"b\": [1, 0.95, true, null], \"c\": {}, \"d\": 1e-05, \"e\": 1.0}");
    }

    @Test
    void cutCollapsesWhitespaceAndMarksTheCut() {
        assertThat(PyText.cut("  a\n\tb   c ", 10)).isEqualTo("a b c");
        assertThat(PyText.cut("abcdefgh", 3)).isEqualTo("abc ...");
        assertThat(PyText.cut(null, 3)).isEmpty();
    }

    @Test
    void aListOfStringsReadsAsPythonsRepr() {
        assertThat(PyText.list(List.of("a", "it's", "x\"y'z"))).isEqualTo("['a', \"it's\", 'x\"y\\'z']");
        assertThat(PyText.list(List.of())).isEqualTo("[]");
    }

    @Test
    void strOfAMissingValueIsNone() throws Exception {
        var n = new ObjectMapper().readTree("{\"t\": true, \"n\": null}");
        assertThat(PyText.str(n.get("missing"))).isEqualTo("None");
        assertThat(PyText.str(n.get("n"))).isEqualTo("None");
        assertThat(PyText.str(n.get("t"))).isEqualTo("True");
    }
}
