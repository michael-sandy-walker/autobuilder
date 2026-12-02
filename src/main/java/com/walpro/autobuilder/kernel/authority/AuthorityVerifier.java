package com.walpro.autobuilder.kernel.authority;

import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.decision.*;
import com.walpro.autobuilder.kernel.domain.authority.*;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.Optional;

/**
 * Checks the runtime actor against the active actor registry and requires a valid
 * grant for every permission and resource resolved for the command. A missing
 * access rule denies authority.
 */
public final class AuthorityVerifier {

    private final CommandAccessResolver accessResolver;

    public AuthorityVerifier(
            CommandAccessResolver accessResolver
    ) {
        this.accessResolver = accessResolver;
    }

    public Optional<Rejected> verify(
            KernelCommand command,
            KernelSnapshot snapshot,
            AuthorityContext context
    ) {

        Actor actor = snapshot.actors().get(
                context.actor()
        );

        if (actor == null || !actor.active()) {
            return Optional.of(Rejected.of(
                    RejectionCode.INSUFFICIENT_AUTHORITY
            ));
        }

        var requirements =
                accessResolver.resolve(command, snapshot);

        if (requirements.isEmpty()
                || requirements.get().isEmpty()) {

            return Optional.of(Rejected.of(
                    RejectionCode.INSUFFICIENT_AUTHORITY,
                    "No access rule registered"
            ));
        }

        for (AccessRequirement requirement
                : requirements.get()) {

            boolean permitted =
                    snapshot.authorityGrants()
                            .values()
                            .stream()
                            .filter(grant ->
                                    grant.actor().equals(actor.id())
                            )
                            .filter(grant ->
                                    grant.isValidAt(
                                            context.decisionTime()
                                    )
                            )
                            .anyMatch(grant ->
                                    grant.permission().equals(
                                            requirement.permission()
                                    )
                                            && grant.scope().contains(
                                            requirement.resource()
                                    )
                            );

            if (!permitted) {
                return Optional.of(Rejected.of(
                        RejectionCode.INSUFFICIENT_AUTHORITY
                ));
            }
        }

        return Optional.empty();
    }
}