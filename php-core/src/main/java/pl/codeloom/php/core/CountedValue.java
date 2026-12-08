package pl.codeloom.php.core;

/**
 * Common abstract base class for refcounted PHP runtime values across {@code php-core} ({@link PhpResource})
 * and {@code php-b1} ({@code B1Counted}).
 *
 * <p>Being an abstract superclass at depth 1 under {@link Object} (rather than a marker interface) lets HotSpot C2
 * compile {@code v instanceof CountedValue} to a single primary-super check at {@code _primary_supers[1]} with
 * zero secondary-supers scan on scalars ({@code B1Bytes}, {@code Long}, {@code Double}, {@code Boolean}, {@code null}).
 */
public abstract class CountedValue {
    protected CountedValue() {}
}
