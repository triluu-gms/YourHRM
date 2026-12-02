package vn.yourhrm.payroll.api;

/**
 * Permission codes owned by Payroll (registered through Payroll's {@code PermissionCatalogue}; owner module
 * {@code pay}, so every code starts with {@code pay.}).
 */
public final class PayrollPermissions {

    private PayrollPermissions() {
    }

    /** The pay component catalogue and its effective-dated versions (BR-PAY-001/004, US-PAY-009). */
    public static final String COMPONENT_VIEW = "pay.component.view";

    /**
     * Create and change pay components, deactivate / reactivate them, and create, change, supersede, activate and
     * retire their versions (BR-PAY-001/004/012).
     */
    public static final String COMPONENT_UPDATE = "pay.component.update";

    /** Formulas and the lookup tables they read (BR-PAY-005, US-PAY-001..007). */
    public static final String FORMULA_VIEW = "pay.formula.view";

    /** Create and change formulas and lookup tables, and publish and retire their versions (BR-PAY-004/005). */
    public static final String FORMULA_UPDATE = "pay.formula.update";
}
