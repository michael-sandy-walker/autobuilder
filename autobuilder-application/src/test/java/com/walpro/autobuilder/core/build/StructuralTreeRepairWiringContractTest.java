package com.walpro.autobuilder.core.build;

import com.walpro.autobuilder.AutobuilderApplication;
import com.walpro.autobuilder.roles.merge.IntegrationCoordinator;
import com.walpro.autobuilder.core.service.ProjectLifecycle;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T4-DR: the repair reaches BOTH of its callers in a real context, by construction.
 *
 * <p><b>The failure this exists to make impossible.</b> {@link StructuralTreeRepair} is injected
 * as {@code @Autowired(required = false)} at two independent sites — the merge path and the
 * start-of-run pass — because both must tolerate slices that do not build the analyzer. A
 * collaborator that is optional is a collaborator that can be silently NULL, and when it is, both
 * repairs stop happening and nothing says so: {@code T3-CA} fires in roughly four runs of sixteen
 * even when perfectly healthy, so ZERO firings is exactly what "no finding arose" looks like too.
 * **A field run cannot tell those apart** — the 2026-09-08 verification runs hit precisely this,
 * where one run's silence was uninformative and the other proved only the start-of-run site.
 *
 * <p>Every existing test wires the collaborator by hand, so a green suite would stay green with
 * the bean unwired. This asserts the two facts that make injection certain instead: the type is a
 * component under the scanned root, and each caller's field asks for it.
 *
 * <p>Follows {@code StateHolderRegistrationContractTest}'s idiom deliberately — this project boots
 * the full context in tests only where it must ({@code FileServiceTest} records why), so the
 * contract is checked by construction rather than by standing a context up.
 */
class StructuralTreeRepairWiringContractTest {

    @Test
    @DisplayName("the repair is a component under the scanned root, so the context will create it")
    void theRepairIsDiscoverableByComponentScan() {
        assertThat(StructuralTreeRepair.class.getAnnotation(Component.class))
                .as("without @Component nothing creates the bean and both callers get null")
                .isNotNull();

        String scanRoot = AutobuilderApplication.class.getPackageName();
        assertThat(StructuralTreeRepair.class.getPackageName())
                .as("a component outside the scanned root is never created")
                .startsWith(scanRoot);
    }

    @Test
    @DisplayName("both paths reach the repair, so neither can be left holding null")
    void everyCallerDeclaresAnInjectedField() {
        // The merge path holds the repair; the start-of-run pass reaches it through the staged lineage repair
        // (T4-MH: the inherited tree is repaired only staged), which takes it in its constructor -- required.
        assertThat(field(IntegrationCoordinator.class, StructuralTreeRepair.class).getAnnotation(Autowired.class))
                .as("IntegrationCoordinator's field is not @Autowired, so the context leaves it null and the repairs silently "
                        + "stop -- indistinguishable from a run with no findings")
                .isNotNull();
        assertThat(java.lang.reflect.Modifier.isFinal(field(StagedLineageRepair.class, StructuralTreeRepair.class)
                .getModifiers())).as("a final field is a constructor argument, so the bean cannot exist without it")
                .isTrue();
        assertThat(java.lang.reflect.Modifier.isFinal(field(ProjectLifecycle.class,
                StagedLineageRepair.class).getModifiers()))
                .as("the start-of-run pass takes the staged lineage repair in its constructor").isTrue();
    }

    private static Field field(Class<?> owner, Class<?> type) {
        List<Field> fields = new ArrayList<>();
        for (Field f : owner.getDeclaredFields()) {
            if (f.getType() == type) fields.add(f);
        }
        assertThat(fields).as("%s must hold one %s", owner.getSimpleName(), type.getSimpleName()).hasSize(1);
        return fields.get(0);
    }

}
