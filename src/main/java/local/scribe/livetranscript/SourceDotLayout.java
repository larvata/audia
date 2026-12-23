package local.scribe.livetranscript;

final class SourceDotLayout {
    // Measure the dot center from the nearest edge of the row. The entire halo
    // must fit inside the bottom corner arc, including the outer margin.
    static int firstCenter(int normal, int radius, int sideInset, float fromBottom, int halo, int margin) {
        if (radius <= fromBottom || radius <= sideInset) return normal;
        double allowed = Math.max(0, radius - halo - margin);
        double dy = radius - fromBottom;
        double dx = Math.sqrt(Math.max(0, allowed * allowed - dy * dy));
        return Math.max(normal, (int) Math.ceil(radius - sideInset - dx));
    }
}
