// src/main/scala/rustapi/MultiDemo.scala
package rustapi
object Main:
  def main(args: Array[String]): Unit =
    val project: RustProjectApi = RustProject.init(ProjectKind.Workspace)
    val project2 = project.newLibrary("tcp")
    val project3 = project.newLibrary("tcp2")
    val project4 = project.newBinary("hello")
    project3.test()
    project.build()
    project4.runArtifact("hello",Nil,true)

end Main
