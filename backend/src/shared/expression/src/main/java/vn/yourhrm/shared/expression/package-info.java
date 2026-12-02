/**
 * YourHRM Formula Language (YFL, ADR-0008): an Excel-like, typed, sandboxed expression language. {@link Yfl} compiles
 * source text against a {@link FunctionSet} (generic functions from {@link StandardFunctions} plus the host's own) and
 * a {@link ReferenceCatalog} (the host's codes) into a {@link CompiledFormula}, a tree of closures that evaluates with
 * exact decimal arithmetic and fixed resource limits. No I/O, reflection, clock, locale or floating point.
 * Open module: payroll, workflow conditions and eligibility rules use it.
 */
@ApplicationModule(displayName = "Shared kernel: expression (YFL)", type = ApplicationModule.Type.OPEN)
package vn.yourhrm.shared.expression;

import org.springframework.modulith.ApplicationModule;
