package io.maga.hyperos.xposed;

import java.util.AbstractSet;
import java.util.Collection;
import java.util.Iterator;
import java.util.Set;
import java.util.Spliterator;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** A scoped override for lowPrioritySections.contains(), not a change to the section set. */
final class AmbientOverrideSet extends AbstractSet<Object> {
    private final Set<Object> delegate;
    private final ThreadLocal<Boolean> ambientOverride;

    @SuppressWarnings("unchecked")
    AmbientOverrideSet(Set<?> delegate, ThreadLocal<Boolean> ambientOverride) {
        this.delegate = (Set<Object>) delegate;
        this.ambientOverride = ambientOverride;
    }

    Set<?> unwrap() { return delegate; }
    static boolean isWrapped(Object set) { return set instanceof AmbientOverrideSet; }

    @Override public boolean contains(Object o) {
        return ambientOverride.get() == Boolean.TRUE || delegate.contains(o);
    }
    @Override public boolean containsAll(Collection<?> c) { return delegate.containsAll(c); }
    @Override public Iterator<Object> iterator() { return delegate.iterator(); }
    @Override public int size() { return delegate.size(); }
    @Override public boolean isEmpty() { return delegate.isEmpty(); }
    @Override public Object[] toArray() { return delegate.toArray(); }
    @Override public <T> T[] toArray(T[] a) { return delegate.toArray(a); }
    @Override public <T> T[] toArray(IntFunction<T[]> generator) {
        return delegate.toArray(generator);
    }
    @Override public boolean add(Object o) { return delegate.add(o); }
    @Override public boolean addAll(Collection<?> c) { return delegate.addAll(c); }
    @Override public boolean remove(Object o) { return delegate.remove(o); }
    @Override public boolean removeAll(Collection<?> c) { return delegate.removeAll(c); }
    @Override public boolean retainAll(Collection<?> c) { return delegate.retainAll(c); }
    @Override public boolean removeIf(Predicate<? super Object> filter) { return delegate.removeIf(filter); }
    @Override public void clear() { delegate.clear(); }
    @Override public void forEach(Consumer<? super Object> action) { delegate.forEach(action); }
    @Override public Spliterator<Object> spliterator() { return delegate.spliterator(); }
    @Override public Stream<Object> stream() { return delegate.stream(); }
    @Override public Stream<Object> parallelStream() { return delegate.parallelStream(); }
    @Override public boolean equals(Object o) {
        return o == this || delegate.equals(o instanceof AmbientOverrideSet wrapped ? wrapped.unwrap() : o);
    }
    @Override public int hashCode() { return delegate.hashCode(); }
    @Override public String toString() { return delegate.toString(); }
}
