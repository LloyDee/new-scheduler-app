package org.volunteers.scheduler.model;

import java.util.Arrays;
import java.util.List;

/** Printed responsibilities only. These never grant application permissions. */
public enum ChartPosition {
    COORDINATOR("Convention Committee Coordinator", Group.COMMITTEE),
    PROGRAM("Program Overseer", Group.COMMITTEE),
    ROOMING("Rooming Overseer", Group.COMMITTEE),
    COORDINATOR_ASSISTANT("Coordinator’s assistant", Group.ASSISTANTS),
    PROGRAM_ASSISTANT("Program assistant", Group.ASSISTANTS),
    ROOMING_ASSISTANT("Rooming assistant", Group.ASSISTANTS),
    AUDITOR("Accounts Auditor", Group.DUTIES),
    SAFETY("Safety Coordinator", Group.DUTIES),
    CHAIRMAN("Convention Chairman", Group.DUTIES),
    CHAIRMAN_ASSISTANT("Convention Chairman’s Assistant", Group.DUTIES);

    public enum Group {
        COMMITTEE("Convention Committee"), ASSISTANTS("Committee Assistants"), DUTIES("Additional responsibilities");
        public final String label;
        Group(String label) { this.label = label; }
        public List<ChartPosition> positions() {
            return Arrays.stream(ChartPosition.values()).filter(p -> p.group == this).toList();
        }
    }

    public final String label;
    public final Group group;
    ChartPosition(String label, Group group) { this.label = label; this.group = group; }
    public boolean multiple() { return group == Group.DUTIES && this != CHAIRMAN; }
}
