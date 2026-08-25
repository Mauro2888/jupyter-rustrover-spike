package dev.jupyterspike.application.kernel

/**
 * Lives here, not in jupyter-domain, because this PR is scoped to not touch
 * jupyter-domain. Architecturally the porting plan's own Domain Model
 * Summary (section 5) lists KernelSession -- and by extension KernelId -- as
 * a Domain-layer aggregate alongside Notebook, not an application type.
 * Moving it there is future work, not a judgment call being made here.
 */
@JvmInline
value class KernelId(val value: String)
