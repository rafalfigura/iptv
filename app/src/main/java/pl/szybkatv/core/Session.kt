package pl.szybkatv.core

/** What was watched to the end in this playback. The last saved position counts, so rewinding the film undoes it. */
class Session<T> {
    /** Value: whether it was watched for the first time. */
    private val done = LinkedHashMap<T, Boolean>()

    /** [first] straight from saving the progress: null when it is not the end yet. */
    fun note(item: T, first: Boolean?) { if (first == null) done.remove(item) else done[item] = first || done[item] == true }

    /** Whether the watched mark was made in this playback and may be undone. */
    fun fresh(item: T) = done[item] == true

    fun take(): Map<T, Boolean> = LinkedHashMap(done).also { done.clear() }
}
