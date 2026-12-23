package app.odicto.mobile.storage;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import java.util.List;

@Dao
public interface HistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) void save(HistoryEntry entry);
    @Query("SELECT * FROM dictation_history ORDER BY createdAt DESC") List<HistoryEntry> list();
    /** What the History page shows. Older rows stay on the phone until the user deletes everything. */
    @Query("SELECT * FROM dictation_history ORDER BY createdAt DESC LIMIT 200") List<HistoryEntry> recent();
    @Query("DELETE FROM dictation_history WHERE id = :id") void delete(String id);
    @Query("DELETE FROM dictation_history") void clear();
}
