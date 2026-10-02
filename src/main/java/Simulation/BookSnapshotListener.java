package Simulation;

@FunctionalInterface
public interface BookSnapshotListener {
    void onSnapshot(BookSnapshot snapshot);
}
