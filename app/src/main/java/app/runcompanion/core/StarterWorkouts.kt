package app.runcompanion.core

/** The six starter workouts from spec section 4.4, loaded into the library on first launch. */
object StarterWorkouts {

    const val JSON = """{
  "workouts": [
    { "name": "6/2 × 6", "steps": [
      { "type": "warmup", "label": "Walk", "endsBy": "time", "value": "5:00" },
      { "repeat": 6, "steps": [
        { "type": "run", "endsBy": "time", "value": "6:00" },
        { "type": "recover", "label": "Walk", "endsBy": "time", "value": "2:00" } ] } ] },
    { "name": "6/1 × 6", "steps": [
      { "type": "warmup", "label": "Walk", "endsBy": "time", "value": "5:00" },
      { "repeat": 6, "steps": [
        { "type": "run", "endsBy": "time", "value": "6:00" },
        { "type": "recover", "label": "Walk", "endsBy": "time", "value": "1:00" } ] } ] },
    { "name": "6/1 × 7", "steps": [
      { "type": "warmup", "label": "Walk", "endsBy": "time", "value": "5:00" },
      { "repeat": 7, "steps": [
        { "type": "run", "endsBy": "time", "value": "6:00" },
        { "type": "recover", "label": "Walk", "endsBy": "time", "value": "1:00" } ] } ] },
    { "name": "8/1 × 7", "steps": [
      { "type": "warmup", "label": "Walk", "endsBy": "time", "value": "5:00" },
      { "repeat": 7, "steps": [
        { "type": "run", "endsBy": "time", "value": "8:00" },
        { "type": "recover", "label": "Walk", "endsBy": "time", "value": "1:00" } ] } ] },
    { "name": "10/1 × 3", "steps": [
      { "type": "warmup", "label": "Walk", "endsBy": "time", "value": "5:00" },
      { "repeat": 3, "steps": [
        { "type": "run", "endsBy": "time", "value": "10:00" },
        { "type": "recover", "label": "Walk", "endsBy": "time", "value": "1:00" } ] } ] },
    { "name": "35 min continuous", "steps": [
      { "type": "warmup", "label": "Walk", "endsBy": "time", "value": "5:00" },
      { "type": "run", "endsBy": "time", "value": "35:00" } ] }
  ]
}"""

    fun load(): List<Workout> = WorkoutCodec.parseLibrary(JSON)
}
