/**
 * T4-MI: the ports the loop's capabilities reach their tools through. Each is implemented by the class that did the
 * work before it existed, and the callers that use only what a port offers hold the port, not the class -- so an
 * implementation can be swapped (a second model provider, another build tool) without touching them.
 *
 * <ul>
 *   <li>{@link com.walpro.autobuilder.port.ModelPort} -- asking the model, recording and replay included
 *       ({@code client.LLMClient}).</li>
 *   <li>{@link com.walpro.autobuilder.port.ResponseParser} -- reading a role's answer into its outcome
 *       ({@code protocol.*.*ResponseParser}).</li>
 *   <li>{@link com.walpro.autobuilder.port.BuildTool} -- running a build command in a tree
 *       ({@code core.build.BuildExecutor}: Maven, or the in-process compiler).</li>
 *   <li>{@link com.walpro.autobuilder.port.ProjectSymbols} -- the types a project's sources define
 *       ({@code core.grounding.SymbolGroundingService}). The project's layout summary was a port already:
 *       {@code analysis.structure.ProjectStructureSummarizer}.</li>
 *   <li>{@link com.walpro.autobuilder.port.ServiceStarter} -- starting the external services a project needs, and
 *       removing them ({@code core.services.ServiceContainers}).</li>
 *   <li>{@link com.walpro.autobuilder.port.CapabilityRunner} -- asking a capability, recorded as an attempt in the
 *       project journal ({@code adapter.AttemptRunner}).</li>
 * </ul>
 *
 * <p>Ports carry the existing value types ({@code BuildOutcome}, the protocol outcomes, the chat messages); they hold
 * no state and no implementation.
 */
package com.walpro.autobuilder.port;
