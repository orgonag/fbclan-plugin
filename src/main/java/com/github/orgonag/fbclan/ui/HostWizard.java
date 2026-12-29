package com.github.orgonag.fbclan.ui;

import com.github.orgonag.fbclan.lfg.Activity;
import com.github.orgonag.fbclan.lfg.Killcounts;
import com.github.orgonag.fbclan.lfg.LootRule;
import com.github.orgonag.fbclan.lfg.Party;
import com.github.orgonag.fbclan.lfg.Role;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.GraphicsConfiguration;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.ItemEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionListener;
import java.text.ParseException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFormattedTextField;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.text.DefaultFormatter;

/**
 * Host (or edit) a party in one view. Which controls show depends on
 * the activity, size and mode, so the view is brought up to date when
 * one of those changes; the preview follows every field.
 */
class HostWizard
{
    private static final List<String> RUN_TYPES = Arrays.asList("Normal", "Learner", "Teacher");
    private static final int WIDTH = 360;
    private static final int MIN_HEIGHT = 560;
    private final Killcounts killcounts;
    private Party editing; // The post being edited, as last seen. Null for a new one.
    private final WhenPicker when;
    private final Function<Party, JComponent> preview;
    private final Consumer<HostWizard> onSubmit;
    private final JDialog dialog;

    private final JComboBox<Object> activityBox = LfgUi.combo(Activity.values());
    private final JCheckBox hardModeBox = LfgUi.checkbox("Hard mode");
    private final JSpinner invocationSpinner = spinner(150, 0, Party.MAX_INVOCATION, 5);
    private final JSpinner sizeSpinner = spinner(5, Party.MIN_CAPACITY, Party.MAX_CAPACITY, 1);
    private final Choice<LootRule> loot = new Choice<>(Arrays.asList(LootRule.values()),
        LootRule::getDisplayName, LootRule.SPLIT, r -> {
            this.lootSet = true;
            changed();
        });
    private final JSpinner minKcSpinner = spinner(0, 0, 100_000, 10);
    private final Choice<String> runType = new Choice<>(RUN_TYPES, s -> s, "Normal", s -> {
        this.runSet = true;
        changed();
    });
    private final JComboBox<Object> hostRoleBox = new JComboBox<>();
    private final Map<Role, JSpinner> coxCounts = new EnumMap<>(Role.class);
    private final JTextField descField = Theme.field("", Party.MAX_DESCRIPTION);
    private final JLabel descCount = Theme.right(Theme.text("", Theme.FAINT));
    private final JLabel worldLabel = Theme.text("", Theme.SOFT);

    private final JTextArea lockedNote = Theme.wrap("Members are accepted, so the activity, size and roles are locked.", Theme.SUB);
    private final JPanel invocationRow = Theme.labeled("Invocation", invocationSpinner);
    private final JPanel minKcRow = Theme.labeled("Min KC (0=any)", minKcSpinner);
    private final JLabel ownKc = Theme.text("", Theme.SUB);
    private final JLabel runTypeLabel = Theme.text("Run type", Theme.SUB);
    private final JPanel roleRow = Theme.labeled("Your role", hostRoleBox);
    private final JPanel seats = Theme.stack(10);
    private final JPanel previewHolder = Theme.stack(0);
    private final JScrollPane scroll;
    private final JTextArea error = Theme.wrap("", Theme.RED);
    private final Btn post = Theme.button("Post party", Btn.Kind.PRIMARY, this::submit);
    private int world;
    private boolean busy;
    private boolean syncing;
    // The host set the party size in this window; a size that came with the activity or a saved setup isn't theirs.
    private boolean sizeChosen;
    // The form opened on the last successful setup and the activity hasn't changed yet.
    private boolean restored;
    // The host set these in this window. A value that came with a saved setup or the post isn't theirs,
    // and neither is one an activity has since cleared.
    private boolean lootSet;
    private boolean kcSet;
    private boolean runSet;

    // A saved setup has no post ID. Only an edit inherits its schedule.
    HostWizard(Window owner, Killcounts killcounts, Party initial, WhenPicker.Limits limits, Function<Party, JComponent> preview, Consumer<HostWizard> onSubmit)
    {
        this.killcounts = killcounts;
        this.editing = initial == null || initial.getId() == null ? null : initial;
        this.preview = preview;
        this.onSubmit = onSubmit;
        this.when = new WhenPicker(editing, limits, this::changed);

        descField.setToolTipText("Optional note (max " + Party.MAX_DESCRIPTION + " chars)");
        if (initial == null) sizeSpinner.setValue(activity().defaultPartySize());
        else populate(initial);
        restored = initial != null && editing == null;
        activityBox.addItemListener(e -> {
            if (e.getStateChange() == ItemEvent.SELECTED && !syncing) switched();
        });
        hardModeBox.addActionListener(e -> sync());
        invocationSpinner.addChangeListener(e -> sync());
        sizeSpinner.addChangeListener(e -> {
            sizeChosen |= !syncing;
            sync();
        });
        minKcSpinner.addChangeListener(e -> {
            kcSet |= !syncing;
            changed();
        });
        hostRoleBox.addActionListener(e -> changed());
        // Unlike a document listener, this hears of an edit after the note box itself. Laid out before the box
        // knows its new text, the form can freeze.
        descField.getDocument().addUndoableEditListener(e -> changed());

        JPanel top = Theme.stack(8);
        top.setBorder(BorderFactory.createEmptyBorder(12, 14, 6, 14));
        top.add(Theme.heading(editing != null ? "Edit your party" : "Host a party"));
        JPanel body = Theme.stack(10);
        body.setBorder(BorderFactory.createEmptyBorder(4, 14, 8, 14));
        body.add(lockedNote);
        body.add(Theme.text("Activity", Theme.SUB));
        body.add(activityBox);
        body.add(hardModeBox);
        body.add(invocationRow);
        body.add(Theme.labeled("Party size", sizeSpinner));
        body.add(when);
        body.add(Theme.text("Loot", Theme.SUB));
        body.add(loot);
        body.add(minKcRow);
        body.add(ownKc);
        body.add(runTypeLabel);
        body.add(runType);
        body.add(roleRow);
        body.add(seats);
        body.add(Theme.text("Note (optional)", Theme.SUB));
        body.add(descField);
        body.add(descCount);
        body.add(Theme.labeled("World", worldLabel));
        body.add(Theme.text("Preview", Theme.SUB));
        body.add(previewHolder);
        // Tracks the window width, so a long note can't widen the form.
        Theme.Viewport bodyHolder = new Theme.Viewport();
        bodyHolder.setBorder(null);
        bodyHolder.add(body, BorderLayout.NORTH);
        scroll = new JScrollPane(bodyHolder);
        scroll.setBorder(null);
        Theme.slim(scroll);
        JPanel footer = Theme.stack(6);
        footer.setBorder(BorderFactory.createEmptyBorder(8, 14, 12, 14));
        error.setVisible(false);
        footer.add(error);
        if (editing != null) post.setText("Save changes");
        footer.add(Theme.row(null, null, LfgUi.pair(Theme.button("Cancel", Btn.Kind.GHOST, this::close), post)));

        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(Theme.BG);
        root.add(top, BorderLayout.NORTH);
        root.add(scroll, BorderLayout.CENTER);
        root.add(footer, BorderLayout.SOUTH);

        dialog = new JDialog(owner, editing != null ? "Final Boss · Edit your party" : "Final Boss · Host a party");
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.getRootPane().registerKeyboardAction(e -> close(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.setContentPane(root);
        sync();
        // As tall as the form where the screen has the room, and inside the screen. The rest scrolls.
        dialog.pack();
        Rectangle screen = screen();
        dialog.setSize(WIDTH, Math.max(MIN_HEIGHT, screen.height));
        dialog.setSize(WIDTH, Math.max(MIN_HEIGHT, Math.min(formHeight(), screen.height)));
        dialog.setLocationRelativeTo(owner);
        dialog.setLocation(dialog.getX(), Math.max(screen.y, Math.min(dialog.getY(), screen.y + screen.height - dialog.getHeight())));
        dialog.setVisible(true);
    }

    // ------------------------------------------------------------ outside

    boolean isOpen()
    {
        return dialog.isDisplayable();
    }

    boolean isEdit()
    {
        return editing != null;
    }

    // Is this window still about that post? Players may come and go while the host types. The setup may not change.
    boolean follow(Party post)
    {
        if (editing == null || post == null) return editing == post;
        if (!post.getId().equals(editing.getId()) || !post.toJson().equals(editing.toJson())) return false;
        boolean was = locked();
        boolean moved = activity() != post.getActivity();
        editing = post;
        if (locked() == was) return true;
        if (!was)
        {
            // Accepted while this window was open: put the locked choices back as the post has them.
            syncing = true;
            compose(post);
            // An activity the host tried on may have cleared these. They go back with it, unless the host set them.
            if (moved && !kcSet) minKcSpinner.setValue(post.getMinKc());
            if (moved && !runSet) runType.set(runType(post));
            syncing = false;
        }
        sync();
        return true;
    }

    void focus()
    {
        dialog.toFront();
    }

    void close()
    {
        dialog.dispose();
    }

    void showError(String message)
    {
        error.setText(message == null ? "" : message);
        error.setVisible(message != null);
        setBusy(busy);
        error.getParent().revalidate();
    }

    void setBusy(boolean busy)
    {
        this.busy = busy;
        post.setEnabled(!busy);
    }

    void setWorld(int world)
    {
        boolean hopped = world != this.world;
        this.world = world;
        worldLabel.setText(world > 0 ? "W" + world + " (your current world)" : "Unknown — log in to a world");
        when.summarize();
        if (hopped) changed();
    }

    // Save against the version last seen here, even if the board has refreshed.
    Party build(String hostRsn, int world)
    {
        try
        {
            sizeSpinner.commitEdit();
            invocationSpinner.commitEdit();
            minKcSpinner.commitEdit();
            for (JSpinner s : coxCounts.values()) s.commitEdit();
        }
        catch (ParseException e)
        {
            throw new IllegalArgumentException("Enter valid numeric values.");
        }
        Activity activity = activity();
        boolean hard = activity.hasHardMode() && hardModeBox.isSelected();
        int capacity = (Integer) sizeSpinner.getValue();
        Map<Role, Integer> counts = new EnumMap<>(Role.class);
        coxCounts.forEach((r, s) -> counts.put(r, (Integer) s.getValue()));
        Party party = Party.builder()
            .id(editing == null ? null : editing.getId())
            .version(editing == null ? 0 : editing.getVersion())
            .hostRsn(hostRsn)
            .activity(activity)
            .hardMode(hard)
            .invocation(activity.usesInvocation() ? (Integer) invocationSpinner.getValue() : 0)
            .capacity(capacity)
            .description(descField.getText())
            .world(world > 0 ? world : null)
            .minKc(activity.hasKillcount() ? (Integer) minKcSpinner.getValue() : 0)
            .lootRule(loot.value())
            .requiredRoles(Role.required(activity, hard, capacity, counts))
            .hostRole(activity.hasRoles() ? (Role) hostRoleBox.getSelectedItem() : null)
            .learner(activity.isRaid() && "Learner".equals(runType.value()))
            .teacher(activity.isRaid() && "Teacher".equals(runType.value()))
            .createdAt(Instant.now())
            .scheduledFor(when.start())
            .applicants(Collections.emptyList())
            .build();
        if (activity.hasRoles() && party.openRoles().isEmpty())
        {
            throw new IllegalArgumentException("Your role has no seat. Lower a role count or pick another role.");
        }
        return party;
    }

    // ------------------------------------------------------------ view

    private void submit()
    {
        onSubmit.accept(this);
    }

    // The server refuses a new activity, mode, size or role once a member is accepted.
    private boolean locked()
    {
        return editing != null && !editing.accepted().isEmpty();
    }

    // A new activity keeps the start time and note, the loot rule unless it came from
    // the last setup, and a size the host chose where it fits. The mode and roles start
    // over. sync() clears what the activity has no use for. The Discord form does the same.
    private void switched()
    {
        Activity activity = activity();
        int size = (Integer) sizeSpinner.getValue();
        syncing = true;
        if (restored)
        {
            // Don't apply another boss's requirements here. What the host set in this window is theirs.
            restored = false;
            if (!lootSet) loot.set(LootRule.SPLIT);
            if (!kcSet) minKcSpinner.setValue(0);
            if (!runSet) runType.set("Normal");
        }
        hardModeBox.setSelected(false);
        invocationSpinner.setValue(150);
        hostRoleBox.removeAllItems();
        coxCounts.clear();
        sizeChosen &= size >= activity.minSize() && size <= activity.getMaxPartySize();
        if (!sizeChosen) sizeSpinner.setValue(activity.defaultPartySize());
        syncing = false;
        sync();
    }

    // Shows the controls the activity uses. Listeners on the widgets adjusted
    // here call back in; the guard stops the nested call.
    private void sync()
    {
        if (syncing) return;
        syncing = true;
        try
        {
            Activity activity = activity();
            int size = clampSize(activity);
            boolean free = !locked();
            lockedNote.setVisible(!free);
            for (JComponent c : new JComponent[]{activityBox, hardModeBox, invocationSpinner, sizeSpinner, hostRoleBox}) c.setEnabled(free);

            hardModeBox.setVisible(activity.hasHardMode());
            hardModeBox.setText(activity == Activity.TOB ? "Hard mode (HMT)" : "Challenge mode (CM)");
            if (!activity.hasHardMode()) hardModeBox.setSelected(false);
            boolean hard = hardModeBox.isSelected();
            invocationRow.setVisible(activity.usesInvocation());
            minKcRow.setVisible(activity.hasKillcount());
            if (!activity.hasKillcount())
            {
                kcSet &= (Integer) minKcSpinner.getValue() == 0;
                put(minKcSpinner, 0);
            }
            Integer mine = !activity.hasKillcount() ? null
                : killcounts.local(activity, hard || (activity.usesInvocation() && (Integer) invocationSpinner.getValue() >= 300));
            ownKc.setVisible(mine != null);
            ownKc.setText("Your KC: " + mine);
            runTypeLabel.setVisible(activity.isRaid());
            runType.setVisible(activity.isRaid());
            if (!activity.isRaid())
            {
                runSet &= "Normal".equals(runType.value());
                runType.set("Normal");
            }

            roleRow.setVisible(activity.hasRoles());
            seats.removeAll();
            if (!activity.hasRoles()) hostRoleBox.removeAllItems();
            else syncRoles(activity, size, hard);
            if (activity == Activity.TOB)
            {
                seats.add(Theme.wrap("Team: " + Role.summarize(Role.tobComposition(size, hard)), Theme.SUB));
            }
            else if (activity == Activity.COX)
            {
                seats.add(Theme.text("Roles wanted (rest = Fill):", Theme.SUB));
                Map<Role, Integer> keep = new EnumMap<>(Role.class);
                coxCounts.forEach((r, s) -> keep.put(r, (Integer) s.getValue()));
                coxCounts.clear();
                int max = (Integer) ((SpinnerNumberModel) sizeSpinner.getModel()).getMaximum();
                for (Role r : Role.playable(activity, hard))
                {
                    if (r.isFill()) continue;
                    JSpinner s = spinner(keep.getOrDefault(r, 0), 0, max, 1);
                    s.setEnabled(free);
                    s.addChangeListener(e -> changed());
                    coxCounts.put(r, s);
                    seats.add(Theme.labeled("  " + r.getDisplayName(), s));
                }
            }
            else if (activity == Activity.BA)
            {
                seats.add(Theme.text("One of each role; a 5th may double up.", Theme.SUB));
            }
            seats.setVisible(seats.getComponentCount() > 0);
        }
        finally
        {
            syncing = false;
        }
        changed();
    }

    // A taller form gets a taller window, downward as far as the screen allows.
    // The window never moves or shrinks by itself, and one the host made shorter
    // stays that way until the form gets taller.
    private void grow()
    {
        if (!dialog.isVisible()) return;
        Component form = scroll.getViewport().getView();
        int was = form.getHeight(); // As laid out before this change.
        int height = formHeight();
        if (form.getPreferredSize().height <= was) return;
        Rectangle screen = screen();
        height = Math.min(height, screen.y + screen.height - dialog.getY());
        if (height <= dialog.getHeight()) return;
        dialog.setSize(dialog.getWidth(), height);
        dialog.validate(); // Before it is drawn, or a scroll bar shows for a moment.
    }

    // The window height that shows the whole form at the window's width.
    private int formHeight()
    {
        dialog.validate();
        return dialog.getHeight() + scroll.getViewport().getView().getPreferredSize().height - scroll.getViewport().getHeight();
    }

    // The part of the window's screen that a taskbar, dock or menu bar leaves free.
    private Rectangle screen()
    {
        GraphicsConfiguration on = dialog.getGraphicsConfiguration();
        Rectangle all = on.getBounds();
        Insets edges = Toolkit.getDefaultToolkit().getScreenInsets(on);
        return new Rectangle(all.x + edges.left, all.y + edges.top, all.width - edges.left - edges.right, all.height - edges.top - edges.bottom);
    }

    // The note's counter and the preview follow every field.
    private void changed()
    {
        if (syncing) return;
        descCount.setText(descField.getText().length() + " / " + Party.MAX_DESCRIPTION);
        // Drawing the card can confirm a number an input method still holds, which comes back here. Only then clear the old card.
        JComponent card = previewCard();
        previewHolder.removeAll();
        previewHolder.add(card);
        previewHolder.revalidate();
        previewHolder.repaint();
        grow();
    }

    private JComponent previewCard()
    {
        try
        {
            return preview.apply(build("You", world));
        }
        catch (IllegalArgumentException e)
        {
            return Theme.wrap(e.getMessage(), Theme.RED);
        }
    }

    // Fill from an existing post or the last successful setup.
    private void populate(Party p)
    {
        compose(p);
        loot.set(p.getLootRule());
        minKcSpinner.setValue(p.getMinKc());
        runType.set(runType(p));
        descField.setText(p.getDescription() == null ? "" : p.getDescription());
    }

    // The choices the server locks once a member is accepted.
    private void compose(Party p)
    {
        activityBox.setSelectedItem(p.getActivity());
        hardModeBox.setSelected(p.isHardMode());
        put(invocationSpinner, p.getInvocation());
        clampSize(p.getActivity());
        SpinnerNumberModel m = (SpinnerNumberModel) sizeSpinner.getModel();
        put(sizeSpinner, Math.max((Integer) m.getMinimum(), Math.min((Integer) m.getMaximum(), p.getCapacity())));
        hostRoleBox.removeAllItems();
        coxCounts.clear();
        if (p.getHostRole() != null)
        {
            hostRoleBox.addItem(p.getHostRole());
            hostRoleBox.setSelectedItem(p.getHostRole());
        }
        if (p.getActivity() == Activity.COX)
        {
            for (Role r : p.getRequiredRoles())
            {
                JSpinner s = coxCounts.computeIfAbsent(r, k -> spinner(0, 0, Party.MAX_CAPACITY, 1));
                s.setValue((Integer) s.getValue() + 1);
            }
        }
    }

    // ------------------------------------------------------------ helpers

    // The host-role choices for this activity, size and mode. Keeps the
    // current pick while it is still valid; otherwise "any role" (the host
    // takes whatever seat is left), the same as a `!lfg` post.
    private void syncRoles(Activity activity, int size, boolean hard)
    {
        Object previous = hostRoleBox.getSelectedItem();
        hostRoleBox.removeAllItems();
        LinkedHashSet<Role> roles = new LinkedHashSet<>(activity == Activity.TOB
            ? Role.tobComposition(size, hard) : Role.playable(activity, hard));
        Role any = Role.any(activity, hard);
        roles.add(any);
        roles.forEach(hostRoleBox::addItem);
        hostRoleBox.setSelectedItem(roles.contains(previous) ? previous : any);
    }

    private static String runType(Party p)
    {
        return p.isLearner() ? "Learner" : p.isTeacher() ? "Teacher" : "Normal";
    }

    private Activity activity()
    {
        return (Activity) activityBox.getSelectedItem();
    }

    // Party size limits follow the activity; returns the clamped size.
    private int clampSize(Activity activity)
    {
        int min = activity.minSize();
        int max = Math.max(min, activity.getMaxPartySize());
        SpinnerNumberModel model = (SpinnerNumberModel) sizeSpinner.getModel();
        int size = Math.max(min, Math.min(max, (Integer) sizeSpinner.getValue()));
        model.setMinimum(min);
        model.setMaximum(max);
        if ((Integer) sizeSpinner.getValue() != size) sizeSpinner.setValue(size);
        return size;
    }

    // Also drops a half-typed number, which setValue leaves in the box when the value stays the same.
    private static void put(JSpinner s, int value)
    {
        s.setValue(value);
        ((JSpinner.DefaultEditor) s.getEditor()).getTextField().setValue(value);
    }

    private static JSpinner spinner(int value, int min, int max, int step)
    {
        JSpinner s = new JSpinner(new SpinnerNumberModel(Math.max(min, Math.min(max, value)), min, max, step));
        JSpinner.DefaultEditor editor = (JSpinner.DefaultEditor) s.getEditor();
        JFormattedTextField box = editor.getTextField();
        // Counts a number as it is typed. Left to the next click, it would redraw the form under that click and lose it.
        ((DefaultFormatter) box.getFormatter()).setCommitsOnValidEdit(true);
        // Swing writes a counted number back into its box. On the way from 300 to 400, that would make 0 of 00.
        editor.dismiss(s);
        s.addChangeListener(e -> {
            if (s.getValue().equals(box.getValue())) return;
            editor.stateChanged(e);
            box.selectAll();
        });
        // Swing puts the cursor in front of the number, where typing 5 makes 53 of a 3. Selected, the 5 replaces it.
        Runnable select = () -> {
            if (box.isEditValid()) box.selectAll();
        };
        box.addFocusListener(new FocusAdapter()
        {
            @Override
            public void focusGained(FocusEvent e)
            {
                SwingUtilities.invokeLater(select);
            }
        });
        box.addMouseListener(new MouseAdapter()
        {
            @Override
            public void mousePressed(MouseEvent e)
            {
                if (SwingUtilities.isLeftMouseButton(e)) select.run();
            }
        });
        // To Swing, a click by a hand that moves a pixel is a drag, which would select less.
        box.removeMouseMotionListener((MouseMotionListener) box.getCaret());
        return s;
    }
}
