package commanddeck.window;

import commanddeck.window.ViewOps.Child;
import commanddeck.window.ViewOps.Part;
import commanddeck.window.ViewOps.Ref;
import commanddeck.window.ViewOps.RowKind;
import commanddeck.window.ViewOps.Trigger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The window's commands followed on a toolkit that holds real widgets (Necesse's forms), where Hytale's page
 * follows them by selector. It keeps the rows appended into each part and the bindings, resolves each command's
 * element to a widget, and turns a widget's click or change into the model's event, with its params and captured
 * values. The toolkit makes the widgets and lays them out; this class never draws.
 *
 * <p>An element the toolkit has no widget for (a child a row kind lacks) is skipped and counted, never an error.
 */
public final class WidgetTree {
    /** One element on screen. */
    public interface Widget {
        /** Sets a property; the value is a String, Boolean or Double, as {@link ViewOps#set} allows. */
        void set(ViewOps.Prop prop, Object value);

        /** A dropdown's entries; other widgets ignore it. */
        default void entries(List<ViewOps.Entry> entries) {}

        /** The value a capture reads: an input's text, a checkbox's Boolean, a dropdown's value; null for others. */
        default Object value() {
            return null;
        }
    }

    /** A row appended into a part: its own widget for {@link Child#NONE}, and one per child it has. */
    public interface Row {
        /** The row's widget for a child, or null when this kind of row has no such child. */
        Widget child(Child child);
    }

    /** What the toolkit provides. Called on the toolkit's own thread, from {@link #apply}. */
    public interface Toolkit {
        /** A part's own widget; for {@link Part#TAB} {@code index} is the tab's ordinal. Null when there is none. */
        Widget part(Part part, int index);

        /** Makes a row of a kind at the end of a part (the list, the rows or the footer). */
        Row append(Part part, RowKind kind, int index);

        /** Removes every row of a part. */
        void clear(Part part);

        /** Called once after each {@link #apply}, so the toolkit can lay out what changed. */
        default void applied() {}
    }

    /**
     * The children each kind of row has, beside the row itself: the same elements as Hytale's row documents, so
     * every toolkit draws the same window. Buttons named by their action ({@code RUN}, {@code DEL}) carry their own
     * text; a {@link Child#BUTTON} is labelled by its {@link Child#BUTTON_LABEL}.
     */
    public static List<Child> children(RowKind kind) {
        return switch (kind) {
            case LIST_ROW -> List.of(Child.BUTTON, Child.BUTTON_LABEL);
            case LIST_HEADING, NOTE_ROW -> List.of();
            case TEXT_ROW, CHECK_ROW, CHOICE_ROW -> List.of(Child.LABEL, Child.INPUT, Child.HINT);
            case STEP_ROW -> List.of(Child.DEPTH, Child.KIND, Child.INPUT, Child.FLAG, Child.FLAG_LABEL, Child.UP, Child.DOWN, Child.OUT,
                Child.IN, Child.DEL);
            case RUN_ROW -> List.of(Child.TEXT, Child.STOP);
            case FORM_FOOTER -> List.of(Child.RUN, Child.ADD_TO_MACRO, Child.FAVORITE);
            case EDITOR_FOOTER -> List.of(Child.SAVE, Child.RUN_MACRO, Child.DELETE, Child.ADD_COMMAND, Child.ADD_WAIT, Child.ADD_LOOP,
                Child.ADD_SEQUENCE, Child.ADD_CALL);
            case RUNS_FOOTER -> List.of(Child.REFRESH, Child.STOP_ALL);
            case LOOP_ROW -> List.of(Child.DEPTH, Child.KIND, Child.LABEL, Child.INPUT, Child.LIMIT, Child.PROBLEM, Child.UP, Child.DOWN,
                Child.OUT, Child.IN, Child.DEL);
            case CONDITION_ROW -> List.of(Child.DEPTH, Child.KIND, Child.TEXT, Child.INPUT, Child.PROBLEM, Child.UP, Child.DOWN, Child.OUT,
                Child.IN, Child.DEL);
            case FIELD_ROW -> List.of(Child.DEPTH, Child.LABEL, Child.INPUT, Child.HINT, Child.CHOICE, Child.X, Child.Y, Child.Z, Child.HERE,
                Child.FLAG, Child.PROBLEM);
            case ADD_CHECK_ROW -> List.of(Child.DEPTH, Child.ADD_CHECK);
        };
    }

    /** An event for the model: its action and data (params plus captured values). */
    public record Event(String action, Map<String, Object> data) {}

    private record Key(Ref ref, Trigger trigger) {}

    private record Bound(String action, Map<String, String> params, Map<String, Ref> captures) {}

    private final Toolkit toolkit;
    private final Map<Part, List<Row>> rows = new HashMap<>();
    private final Map<Key, Bound> bindings = new HashMap<>();
    private int missing;

    public WidgetTree(Toolkit toolkit) {
        this.toolkit = toolkit;
    }

    /** Starts over, for the window's first draw: every part's rows and every binding go. */
    public void reset() {
        for (Part p : rows.keySet()) toolkit.clear(p);
        rows.clear();
        bindings.clear();
    }

    /** Follows the commands in order. */
    public void apply(ViewOps ops) {
        for (ViewOps.Op op : ops.ops()) {
            if (op instanceof ViewOps.Set s) {
                Widget w = widget(s.ref());
                if (w != null) w.set(s.prop(), s.value());
            } else if (op instanceof ViewOps.Entries e) {
                Widget w = widget(e.ref());
                if (w != null) w.entries(e.entries());
            } else if (op instanceof ViewOps.Clear c) {
                toolkit.clear(c.part());
                rows.remove(c.part());
                for (Iterator<Key> i = bindings.keySet().iterator(); i.hasNext();) {
                    Ref r = i.next().ref();
                    if (r.part() == c.part() && r.index() >= 0) i.remove();
                }
            } else if (op instanceof ViewOps.Append a) {
                List<Row> list = rows.computeIfAbsent(a.part(), p -> new ArrayList<>());
                list.add(toolkit.append(a.part(), a.kind(), list.size()));
            } else if (op instanceof ViewOps.Bind b) {
                bindings.put(new Key(b.ref(), b.trigger()), new Bound(b.action(), b.params(), b.captures()));
            }
        }
        toolkit.applied();
    }

    /** The widget for an element, or null (counted in {@link #missing}). */
    public Widget widget(Ref ref) {
        Widget w;
        if (ref.part() == Part.TAB || ref.index() < 0) {
            w = ref.child() == Child.NONE ? toolkit.part(ref.part(), ref.index()) : null;
        } else {
            List<Row> list = rows.get(ref.part());
            Row row = list == null || ref.index() >= list.size() ? null : list.get(ref.index());
            w = row == null ? null : row.child(ref.child());
        }
        if (w == null) missing++;
        return w;
    }

    /** How many commands named an element there was no widget for, so far. */
    public int missing() {
        return missing;
    }

    /** How many rows a part has now. */
    public int rows(Part part) {
        List<Row> list = rows.get(part);
        return list == null ? 0 : list.size();
    }

    /** Whether the element has a binding for the trigger (a button with none does nothing). */
    public boolean bound(Ref ref, Trigger trigger) {
        return bindings.containsKey(new Key(ref, trigger));
    }

    /** The model's event for a click or change on an element, or null when nothing is bound to it. */
    public Event fire(Ref ref, Trigger trigger) {
        Bound b = bindings.get(new Key(ref, trigger));
        if (b == null) return null;
        Map<String, Object> data = new LinkedHashMap<>(b.params());
        for (Map.Entry<String, Ref> c : b.captures().entrySet()) {
            Widget w = widget(c.getValue());
            Object v = w == null ? null : w.value();
            if (v != null) data.put(c.getKey(), v);
        }
        return new Event(b.action(), data);
    }
}
