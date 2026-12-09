package rePack;

import java.util.Iterator;

import allMains.CPBase;
import allMains.CirclePack;
import combinatorics.komplex.DcelFace;
import combinatorics.komplex.HalfEdge;
import combinatorics.komplex.Vertex;
import complex.Complex;
import dcel.PackDCEL;
import input.CommandStrParser;
import listManip.HalfLink;
import math.CirMatrix;
import math.Mobius;
import packing.PackData;

/**
 * This is a class for circle packing via the
 * use of (intrinsic) schwarzians on the edges 
 * of a triangulation. The routines were developed
 * with the aid of Claude, 12/2026. Claude provided
 * Java code which I include here, but we will be
 * replacing many of Clauds's routines and variable 
 * by things already available in CirclePack. We
 * will also be experimenting with expanded 
 * coverage. For example, we can work with layouts
 * on the sphere or the eucl plane (probably not the
 * hyperbolic plane, since layouts could easily
 * excape the disc), possibly triangulations with
 * boundary, build meromorphic functions on compact
 * surfaces (as with Weierstrasse functions), and
 * so forth.
 * 
 * Routines will be static for now.
 * 
 */
public class SchwarzPacker {

	// return codes for 'schwarzianPack' (negative = failure)
	public static final int PACK_EMPTY=-1;        // no data or hes<=0
	public static final int SCH_NOT_TRIANGULATION=-2; // not a closed triangulation of the sphere
	public static final int SCH_BAD_AIM=-3;           // aim not a positive multiple of 2pi
	public static final int SCH_DEGREE=-4;            // degree < 2k+1 at some vertex
	public static final int BR_PT_COUNT_ERROR=-5;            // total branching odd
	public static final int SCH_NEIGHBOR=-6;          // half-branching vertex has a branched neighbor
	public static final int SCH_NO_CONVERGENCE=-7;    // solver failed from both starts
	public static final int SCH_LAYOUT=-8;            // layout failed or inconsistent

	// tolerances and limits (adjustable)
	public static double SCH_RESID_TOL=1e-11;   // max |residual| for success
	public static double SCH_LAYOUT_TOL=1e-6;   // max tangency error accepted after layout
	public static double SCH_MAX_LOG_STEP=2.0;  // largest change in log(x) per step
	public static int SCH_MAX_ITER=500;         // LM iterations per start
	public static int SCH_DENSE_LIMIT=600;      // dense Cholesky up to this many edges, else CG

	static final double SQ3=Math.sqrt(3.0);

// =====================================================================
//     Branched packings of the sphere via intrinsic schwarzians
// =====================================================================
//
// Overview (see the accompanying summary documents):
//  - unknowns: one value per (undirected) edge, x = sqrt(3)*(1-s),
//    s the intrinsic schwarzian; the only constraint is s<1 (x>0);
//  - closure with winding k at vertex v: push a vector w through the
//    flower by T(x)=[[x,-1],[1,0]] and add up the angle it turns at
//    each step; the total must be k*pi for w=(1,0),(0,1),(1,1). This
//    gives 3 equations per vertex, 3V in all, for E=3V-6 unknowns
//    (6 redundant, reflecting the Mobius group);
//  - Levenberg-Marquardt on all 3V equations in the variables log(x),
//    damped with the identity; default start from uniform flowers,
//    fallback start from the unbranched packing;
//  - layout by face frames: each face carries a 'Mobius' from the
//    base face (circles of radius sqrt(3) centered at 1-i*sqrt(3),
//    1+i*sqrt(3), -2), so each circle is a base circle mapped by a
//    product of exactly known matrices;
//  - normalize: centroid of the edge tangency points at the origin,
//    then alpha's circle centered at the north pole.
//
// Data used while processing (all accessible in a debugger):
//  - 'HalfEdge.eutil': index (1..E) of the undirected edge, shared by
//    twins; 'x[eutil-1]' is the current value for that edge;
//  - 'HalfEdge.schwarzian': updated with each accepted solver step
//    (restored to the original values if the solve fails);
//  - 'Vertex.spokes': counterclockwise spokes (from 'getSpokes');
//  - face frames ('Mobius') and circles ('CirMatrix', CirclePack's
//    usual plane: z=tan(phi/2)e^{i theta}) indexed by 'faceIndx' and
//    vertex index.

/**
 * Compute a (possibly branched) tangency packing of the sphere by
 * solving for its intrinsic schwarzians. The prescribed branching is
 * read from 'Vertex.aim': aim 2*pi*k means the petals wrap k times
 * about the vertex (k=1 is unbranched); a negative aim (e.g. -1)
 * is treated as 2*pi. On success the schwarzians are stored in every
 * 'HalfEdge' (both twins), the circles are laid out along
 * 'PackDCEL.layoutOrder' using face frames, normalized so the centroid
 * of the edge tangency points is at the origin and the vertex of
 * 'PackDCEL.alpha' is at the north pole, and stored as spherical
 * centers (theta,phi) and radii.
 *
 * @param p PackData, triangulation of the sphere with hes>0
 * @param UseSchwarzians boolean: true, then use current 
 *        schwarzians as seed.
 * @return int: LM iteration count (>=0) on success; on failure one of
 *   PACK_EMPTY (-1), SCH_NOT_TRIANGULATION (-2), SCH_BAD_AIM (-3),
 *   SCH_DEGREE (-4), BR_PT_COUNT_ERROR (-5), SCH_NEIGHBOR (-6),
 *   SCH_NO_CONVERGENCE (-7), SCH_LAYOUT (-8). Details go to
 *   'CirclePack.cpb.errMsg'.
 */
public static int schwarzianPack(PackData p,boolean UseSchwarzians) {
	if (p==null || !p.status || p.packDCEL==null)
		return PACK_EMPTY;
	boolean compact=(p.getBdryCompCount()==0); // compact surface?
	boolean pseudoBdry=false; // are any aims set to -1?
	PackDCEL pdcel=p.packDCEL;
	int V=pdcel.vertCount;
	int NE=pdcel.edgeCount;  // halfedges, indexed 1..NE
	int F=pdcel.faceCount;   // faces, indexed 1..F

/* depend on calling routine data		
	// ---- closed triangulation of the sphere? ----
	for (int h=1;h<=NE;h++) {
		HalfEdge he=pdcel.edges[h];
		if (he==null || he.twin==null || he.twin.twin!=he || he.next==null ||
				he.face==null || he.face.faceIndx<1 || he.face.faceIndx>F ||
				he.next.next.next!=he || he.next.origin!=he.twin.origin) {
			CirclePack.cpb.errMsg("schwarzianPack: halfedge "+h+
					" is not part of a closed triangulation");
			return SCH_NOT_TRIANGULATION;
		}
	}
	if (NE%2!=0 || V-NE/2+F!=2) {
		CirclePack.cpb.errMsg("schwarzianPack: Euler characteristic is "+
				(V-NE/2+F)+", not 2");
		return SCH_NOT_TRIANGULATION;
	}
*/
	
	// ---- undirected edges: 'eutil' = 1..E, shared by twins ----
	int E=NE/2;
	for (int h=1;h<=NE;h++)
		pdcel.edges[h].eutil=0;
	HalfEdge[] edgeRep=new HalfEdge[E+1]; // a representative halfedge of each edge
	int tick=0;
	for (int h=1;h<=NE;h++) {
		HalfEdge he=pdcel.edges[h];
		if (he.eutil==0) {
			tick++;
			he.eutil=tick;
			he.twin.eutil=tick;
			edgeRep[tick]=he;
		}
	}

	// ---- flowers: counterclockwise spokes, and edge numbers ----
	int[][] flower=new int[V+1][];  // flower[v][j] = eutil-1 of j-th spoke
	for (int v=1;v<=V;v++) {
		Vertex vert=pdcel.vertices[v];
		HalfLink spokes=vert.getSpokes(null);
		vert.spokes=spokes.toArray(new HalfEdge[0]);
		flower[v]=new int[vert.spokes.length];
		for (int j=0;j<vert.spokes.length;j++)
			flower[v][j]=vert.spokes[j].eutil-1;
	}

	// ---- windings from aims, and admissibility
	//      established in calling routine ----
	int[] kv=new int[V+1];
	int totalBranch=0;
	for (int v=1;v<=V;v++) {
		Vertex vert=pdcel.vertices[v];
//-1 means 'do not adjust', e.g., bdry vertices		
//		double aim=(vert.aim<0.0) ? CPBase.pi2 : vert.aim; 
		double kk=vert.aim/CPBase.pi2;
		if (kk>0) {
			int k=(int)Math.round(kk);
			if (k<1 || Math.abs(kk-k)>1e-6) {
				CirclePack.cpb.errMsg("schwarzianPack: aim at vertex "+v+
					" is not a positive multiple of 2pi");
				return SCH_BAD_AIM;
			}
			if (flower[v].length<2*k+1) {
				CirclePack.cpb.errMsg("schwarzianPack: vertex "+v+" has degree "+
						flower[v].length+", too small for winding "+k);
				return SCH_DEGREE;
			}
			kv[v]=k;
			totalBranch+=k-1;
		}
		else {
			pseudoBdry=true;
			kv[v]=-1;
		}
	}
	if (compact && !pseudoBdry && totalBranch%2!=0) {
		CirclePack.cpb.errMsg("schwarzianPack: total branching "+totalBranch+" is odd");
		return BR_PT_COUNT_ERROR;
	}
	// for sphere only, if half branching at one point, no
	//     neighbor can also branch
	if ((V-NE/2+F)==2) { // for sphere only
		for (int v=1;v<=V && totalBranch>0;v++) {
			if (2*(kv[v]-1)!=totalBranch)
				continue;
			for (HalfEdge spoke : pdcel.vertices[v].spokes) {
				int w=spoke.twin.origin.vertIndx;
				if (kv[w]>1) {
					CirclePack.cpb.errMsg("schwarzianPack: vertex "+v+" carries half "+
						"the branching, but its neighbor "+w+" is also branched");
					return SCH_NEIGHBOR;
				}
			}
		}
	}

	// ---- solve, default start then fallback start ----
	double[] original=new double[E+1];  // to restore on failure
	for (int e=1;e<=E;e++)
		original[e]=edgeRep[e].getSchwarzian();
	int[] iters={0};
	String[] msg={""};
	double[] x=schLM(schUniformStart(edgeRep,flower,kv),flower,kv,edgeRep,iters,msg);
	if (x==null) {
		String firstMsg=msg[0];
		if (totalBranch>0) {
			int[] k1=new int[V+1];
			for (int v=1;v<=V;v++)
				k1[v]=1;
			double[] xu=schLM(schUniformStart(edgeRep,flower,k1),flower,k1,edgeRep,iters,msg);
			if (xu!=null)
				x=schLM(xu,flower,kv,edgeRep,iters,msg);
		}
		if (x==null) {
			for (int e=1;e<=E;e++) {
				edgeRep[e].setSchwarzian(original[e]);
				edgeRep[e].twin.setSchwarzian(original[e]);
			}
			CirclePack.cpb.errMsg("schwarzianPack: no convergence; default start: "+
					firstMsg+"; fallback start: "+msg[0]);
			return SCH_NO_CONVERGENCE;
		}
	}
	schStore(x,edgeRep); // final schwarzians in both halfedges

	// ---- layout by face frames along 'layoutOrder' ----
	CirMatrix[] circle=new CirMatrix[V+1];
	double err=schLayout(pdcel,circle,msg);
	if (Double.isNaN(err) || err>SCH_LAYOUT_TOL) {
		CirclePack.cpb.errMsg("schwarzianPack: layout failed: "+
				(Double.isNaN(err) ? msg[0] : "tangency error "+err));
		return SCH_LAYOUT;
	}
	
	// ---- store centers (theta,phi) and radii ----

	for (int v=1;v<=V;v++) {
		double[] cap=schCap(circle[v]);
		p.setCenter(v,new Complex(cap[0],cap[1]));
		p.setRadius(v,cap[2]);
	}
//	schNormalize(pdcel,circle,alphaVert);
	CommandStrParser.jexecute(p,"NSPole");
	CommandStrParser.jexecute(p,"set_Mobius -N A");
	CommandStrParser.jexecute(p,"mobius a");

	p.fillcurves();
	return iters[0];
}

// ---------------------------------------------------------------------
//  Equations: turning angles (winding-aware), with exact derivatives
// ---------------------------------------------------------------------

static final double[][] SCH_REFS={{1,0},{0,1},{1/Math.sqrt(2),1/Math.sqrt(2)}};

/**
 * Residuals r[3(v-1)+row] = (total turning angle of reference vector
 * 'row' through the flower of v) - k_v*pi. If 'jac' is not null, also
 * jac[v][row][j] = d r / d x(flower[v][j]).
 */
static double[] schResiduals(double[] x,int[][] flower,int[] kv,double[][][] jac) {
	int V=flower.length-1;
	double[] r=new double[3*V];
	for (int v=1;v<=V;v++) {
		int[] fe=flower[v];
		int n=fe.length;
		double[] ux=new double[n];
		double[] q=new double[n];
		for (int row=0;row<3;row++) {
			double wx=SCH_REFS[row][0];
			double wy=SCH_REFS[row][1];
			double tot=0.0;
			for (int j=0;j<n;j++) {
				double a=x[fe[j]]*wx-wy; // T(x)w = (x*wx-wy, wx)
				double b=wx;
				tot+=Math.atan2(wx*b-wy*a,wx*a+wy*b);
				ux[j]=wx;
				q[j]=a*a+b*b;
				double nm=Math.sqrt(q[j]);
				wx=a/nm;
				wy=b/nm;
			}
			r[3*(v-1)+row]=tot-kv[v]*Math.PI;
			if (jac!=null) {
				double g=1.0; // product of d(angle)/d(direction) of later steps
				for (int j=n-1;j>=0;j--) {
					jac[v][row][j]=-g*ux[j]*ux[j]/q[j];
					g/=q[j];
				}
			}
		}
	}
	return r;
}

/** Default start: average over the schwarzians of uniform flowers
 * two ends of 2*cos(k*pi/degree). */
static double[] schUniformStart(HalfEdge[] edgeRep,int[][] flower,int[] kv) {
	int E=edgeRep.length-1;
	double[] x0=new double[E];
	for (int e=1;e<=E;e++) {
		int v=edgeRep[e].origin.vertIndx;
		int w=edgeRep[e].twin.origin.vertIndx;
		x0[e-1]=Math.cos(kv[v]*Math.PI/flower[v].length)+
				Math.cos(kv[w]*Math.PI/flower[w].length);
	}
	return x0;
}

/** Put s=1-x/sqrt(3) into both halfedges of each edge. */
static void schStore(double[] x,HalfEdge[] edgeRep) {
	for (int e=1;e<edgeRep.length;e++) {
		double s=1.0-x[e-1]/SQ3;
		edgeRep[e].setSchwarzian(s);
		edgeRep[e].twin.setSchwarzian(s);
	}
}

static double schMaxAbs(double[] r) {
	double m=0;
	for (double t:r)
		m=Math.max(m,Math.abs(t));
	return m;
}

// ---------------------------------------------------------------------
//  Levenberg-Marquardt in y=log(x), identity damping
// ---------------------------------------------------------------------

/**
 * @return solution x, or null if the run stalled or hit the iteration
 * limit ('msg[0]' says which); 'iters[0]' is incremented per iteration.
 * Each accepted step writes the current schwarzians into the halfedges.
 */
static double[] schLM(double[] x0,int[][] flower,int[] kv,HalfEdge[] edgeRep,
		int[] iters,String[] msg) {
	int V=flower.length-1;
	int E=x0.length;
	double[] y=new double[E];
	for (int e=0;e<E;e++)
		y[e]=Math.log(x0[e]);
	double[][][] jac=new double[V+1][3][];
	for (int v=1;v<=V;v++)
		for (int row=0;row<3;row++)
			jac[v][row]=new double[flower[v].length];
	double[] xc=x0.clone();
	double[] r=schResidualsLog(xc,flower,kv,jac);
	double f=0.5*schDot(r,r);
	double mu=0.0;
	double nu=2.0;
	int stallCount=0;
	for (int it=0;it<SCH_MAX_ITER;it++) {
		if (schMaxAbs(r)<SCH_RESID_TOL)
			return xc;
		iters[0]++;
		double[] g=new double[E];  // J^T r
		double dmax=0.0;
		double[] diag=new double[E];
		for (int v=1;v<=V;v++) {
			int[] fe=flower[v];
			for (int row=0;row<3;row++) {
				double rr=r[3*(v-1)+row];
				for (int j=0;j<fe.length;j++) {
					double jv=jac[v][row][j];
					g[fe[j]]+=jv*rr;
					diag[fe[j]]+=jv*jv;
				}
			}
		}
		for (double dd:diag)
			dmax=Math.max(dmax,dd);
		if (it==0)
			mu=1e-3*dmax;
		double[][] N=(E<=SCH_DENSE_LIMIT) ? schNormalMatrix(jac,flower,E) : null;
		boolean accepted=false;
		for (int tries=0;tries<60 && !accepted;tries++) {
			double[] delta=(N!=null) ? schCholesky(N,mu,g) : schCG(jac,flower,mu,g);
			if (delta==null) {
				mu*=nu;
				nu*=2;
				continue;
			}
			double t=1.0;
			double dm=schMaxAbs(delta);
			if (dm>SCH_MAX_LOG_STEP)
				t=SCH_MAX_LOG_STEP/dm;
			double[] yn=new double[E];
			double[] xn=new double[E];
			for (int e=0;e<E;e++) {
				yn[e]=y[e]+t*delta[e];
				xn[e]=Math.exp(yn[e]);
			}
			double[] rn=schResiduals(xn,flower,kv,null);
			double fn=0.5*schDot(rn,rn);
			double pred=-(t*schDot(g,delta)+0.5*t*t*schQuad(jac,flower,delta));
			if (fn<f && Double.isFinite(fn)) {
				double rho=(pred>0) ? (f-fn)/pred : 0.5;
				double relDrop=(f-fn)/Math.max(f,1e-300);
				y=yn;
				xc=xn;
				f=fn;
				r=schResidualsLog(xc,flower,kv,jac);
				schStore(xc,edgeRep); // current values visible in the halfedges
				mu*=Math.max(1.0/3.0,1.0-Math.pow(2*rho-1,3));
				nu=2.0;
				accepted=true;
				stallCount=(relDrop<1e-10) ? stallCount+1 : 0;
			}
			else {
				mu*=nu;
				nu*=2;
				if (mu>1e20)
					break;
			}
		}
		if (!accepted || stallCount>=20) {
			msg[0]=String.format("stalled with residual %.2e after %d iterations",
					schMaxAbs(r),it+1);
			return null;
		}
	}
	if (schMaxAbs(r)<SCH_RESID_TOL)
		return xc;
	msg[0]=String.format("iteration limit reached with residual %.2e",schMaxAbs(r));
	return null;
}

/** Residuals, with Jacobian taken with respect to y=log(x). */
static double[] schResidualsLog(double[] x,int[][] flower,int[] kv,double[][][] jac) {
	double[] r=schResiduals(x,flower,kv,jac);
	for (int v=1;v<flower.length;v++)
		for (int row=0;row<3;row++)
			for (int j=0;j<flower[v].length;j++)
				jac[v][row][j]*=x[flower[v][j]];
	return r;
}

static double schDot(double[] a,double[] b) {
	double s=0;
	for (int i=0;i<a.length;i++)
		s+=a[i]*b[i];
	return s;
}

/** |J d|^2 */
static double schQuad(double[][][] jac,int[][] flower,double[] d) {
	double s=0;
	for (int v=1;v<flower.length;v++)
		for (int row=0;row<3;row++) {
			double t=0;
			for (int j=0;j<flower[v].length;j++)
				t+=jac[v][row][j]*d[flower[v][j]];
			s+=t*t;
		}
	return s;
}

/** Dense J^T J, built vertex by vertex. */
static double[][] schNormalMatrix(double[][][] jac,int[][] flower,int E) {
	double[][] N=new double[E][E];
	for (int v=1;v<flower.length;v++) {
		int[] fe=flower[v];
		for (int row=0;row<3;row++) {
			double[] jr=jac[v][row];
			for (int a=0;a<fe.length;a++)
				for (int b=0;b<fe.length;b++)
					N[fe[a]][fe[b]]+=jr[a]*jr[b];
		}
	}
	return N;
}

/** Solve (N + mu I) d = -g by Cholesky; null if not positive definite. */
static double[] schCholesky(double[][] N,double mu,double[] g) {
	int n=g.length;
	double[][] L=new double[n][];
	for (int i=0;i<n;i++) {
		L[i]=new double[i+1];
		for (int j=0;j<=i;j++) {
			double s=N[i][j]+((i==j) ? mu : 0.0);
			for (int m=0;m<j;m++)
				s-=L[i][m]*L[j][m];
			if (i==j) {
				if (s<=0)
					return null;
				L[i][i]=Math.sqrt(s);
			}
			else
				L[i][j]=s/L[j][j];
		}
	}
	double[] yv=new double[n];
	for (int i=0;i<n;i++) {
		double s=-g[i];
		for (int m=0;m<i;m++)
			s-=L[i][m]*yv[m];
		yv[i]=s/L[i][i];
	}
	double[] d=new double[n];
	for (int i=n-1;i>=0;i--) {
		double s=yv[i];
		for (int m=i+1;m<n;m++)
			s-=L[m][i]*d[m];
		d[i]=s/L[i][i];
	}
	return d;
}

/** Matrix-free conjugate gradients for (J^T J + mu I) d = -g (large problems). */
static double[] schCG(double[][][] jac,int[][] flower,double mu,double[] g) {
	int n=g.length;
	double[] d=new double[n];
	double[] res=new double[n];
	double[] pre=new double[n];
	for (int v=1;v<flower.length;v++)
		for (int row=0;row<3;row++)
			for (int j=0;j<flower[v].length;j++)
				pre[flower[v][j]]+=jac[v][row][j]*jac[v][row][j];
	for (int e=0;e<n;e++) {
		pre[e]=1.0/(pre[e]+mu);
		res[e]=-g[e];
	}
	double[] z=new double[n];
	double[] pp=new double[n];
	for (int e=0;e<n;e++) {
		z[e]=pre[e]*res[e];
		pp[e]=z[e];
	}
	double rz=schDot(res,z);
	double r0=Math.sqrt(schDot(res,res));
	for (int it=0;it<4*n && Math.sqrt(schDot(res,res))>1e-13*r0;it++) {
		double[] Ap=new double[n];
		for (int v=1;v<flower.length;v++)
			for (int row=0;row<3;row++) {
				double t=0;
				for (int j=0;j<flower[v].length;j++)
					t+=jac[v][row][j]*pp[flower[v][j]];
				for (int j=0;j<flower[v].length;j++)
					Ap[flower[v][j]]+=jac[v][row][j]*t;
			}
		for (int e=0;e<n;e++)
			Ap[e]+=mu*pp[e];
		double alpha=rz/schDot(pp,Ap);
		for (int e=0;e<n;e++) {
			d[e]+=alpha*pp[e];
			res[e]-=alpha*Ap[e];
			z[e]=pre[e]*res[e];
		}
		double rzn=schDot(res,z);
		double beta=rzn/rz;
		rz=rzn;
		for (int e=0;e<n;e++)
			pp[e]=z[e]+beta*pp[e];
	}
	return d;
}

// ---------------------------------------------------------------------
//  Circles as 'CirMatrix' (CirclePack convention: interior is
//  {z: A|z|^2 + b z + conj(b) conj(z) + d < 0}, z = tan(phi/2)e^{i theta})
// ---------------------------------------------------------------------

/** CirMatrix for the euclidean disc |z-c|<r. */
static CirMatrix schDisc(Complex c,double r) {
	CirMatrix C=new CirMatrix();
	C.a=new Complex(1.0);
	C.b=c.conj().times(-1.0);
	C.c=c.times(-1.0);
	C.d=new Complex(c.x*c.x+c.y*c.y-r*r);
	return C;
}

/** Image of a disc under Mobius M, scaled so |det|=1 (orientation kept). */
static CirMatrix schApply(Mobius M,CirMatrix C) {
	// with H=conj(C) (so that q=v^*Hv, v=(z,1)): H'=Mi^* H Mi, C'=conj(H')
	Mobius Mi=(Mobius)M.inverse();
	Complex h00=C.a.conj(), h01=C.b.conj(), h10=C.c.conj(), h11=C.d.conj();
	// H*Mi
	Complex p00=h00.times(Mi.a).plus(h01.times(Mi.c));
	Complex p01=h00.times(Mi.b).plus(h01.times(Mi.d));
	Complex p10=h10.times(Mi.a).plus(h11.times(Mi.c));
	Complex p11=h10.times(Mi.b).plus(h11.times(Mi.d));
	// Mi^* (H Mi), Mi^* = [[conj a, conj c],[conj b, conj d]]
	Complex q00=Mi.a.conj().times(p00).plus(Mi.c.conj().times(p10));
	Complex q01=Mi.a.conj().times(p01).plus(Mi.c.conj().times(p11));
	Complex q11=Mi.b.conj().times(p01).plus(Mi.d.conj().times(p11));
	double A=q00.x;
	double D=q11.x;
	double det=A*D-q01.absSq();
	double sc=1.0/Math.sqrt(Math.abs(det));
	CirMatrix out=new CirMatrix();
	out.a=new Complex(A*sc);
	out.b=q01.conj().times(sc);
	out.c=q01.times(sc);
	out.d=new Complex(D*sc);
	return out;
}

/** Spherical cap {theta, phi, radius} of a CirMatrix. */
static double[] schCap(CirMatrix C) {
	double A=C.a.x;
	double D=C.d.x;
	double mx=-C.b.x;
	double my=C.b.y;
	double mz=(A-D)/2;
	double nm=Math.sqrt(mx*mx+my*my+mz*mz);
	double cosr=Math.max(-1,Math.min(1,(A+D)/2/nm));
	return new double[] {Math.atan2(my,mx),
			Math.acos(Math.max(-1,Math.min(1,mz/nm))),Math.acos(cosr)};
}

static double[] schUnit(double theta,double phi) {
	return new double[] {Math.sin(phi)*Math.cos(theta),
			Math.sin(phi)*Math.sin(theta),Math.cos(phi)};
}

/** Tangency point of two tangent discs, homogeneous {z0,z1} (z=z0/z1). */
static Complex[] schTangency(CirMatrix C1,CirMatrix C2) {
	// work with H=conj(C): A, B=H01=conj(C.b), D
	double A1=C1.a.x, D1=C1.d.x, A2=C2.a.x, D2=C2.d.x;
	Complex B1=C1.b.conj(), B2=C2.b.conj();
	double c1=A1*D2+D1*A2-2*(B1.x*B2.x+B1.y*B2.y);
	double det2=A2*D2-B2.absSq();
	double t0=-c1/(2*det2);
	double A=A1+t0*A2;
	double D=D1+t0*D2;
	Complex B=B1.plus(B2.times(t0));
	// null vector of [[A,B],[conj B,D]]: (-B, A) or (D, -conj B)
	if (B.absSq()+A*A>=D*D+B.absSq())
		return new Complex[] {B.times(-1.0),new Complex(A)};
	return new Complex[] {new Complex(D),B.conj().times(-1.0)};
}

/** Homogeneous point -> unit vector (z=tan(phi/2)e^{i theta}). */
static double[] schSph(Complex[] u) {
	double na=u[0].absSq(), nb=u[1].absSq(), den=na+nb;
	Complex w=u[0].times(u[1].conj()); // z0*conj(z1)
	return new double[] {2*w.x/den,2*w.y/den,(nb-na)/den};
}

static Complex[] schHom(double[] X) {
	Complex[] u={new Complex(X[0],X[1]),new Complex(1+X[2])};
	Complex[] w={new Complex(1-X[2]),new Complex(X[0],-X[1])};
	return (u[0].absSq()+u[1].absSq()>=w[0].absSq()+w[1].absSq()) ? u : w;
}

/**
 * Apply Mobius to projective point (u[0],u[1]).
 * @param M Mobius
 * @param u Complex[2]
 * @return new Complex[2]
 */
static Complex[] schApplyPt(Mobius M,Complex[] u) {
	return new Complex[] {M.a.times(u[0]).plus(M.b.times(u[1])),
			M.c.times(u[0]).plus(M.d.times(u[1]))};
}

/** Mobius taking homogeneous points src[0..2] to dst[0..2]. */
static Mobius schMob3(Complex[][] src,Complex[][] dst) {
	Mobius S=schToZeroInfOne(src[0],src[1],src[2]);
	Mobius T=schToZeroInfOne(dst[0],dst[1],dst[2]);
	Mobius M=(Mobius)((Mobius)T.inverse()).rmultby(S);
	M.normalize();
	return M;
}

/** Mobius sending u1 -> 0, u2 -> infinity, u3 -> 1. */
static Mobius schToZeroInfOne(Complex[] u1,Complex[] u2,Complex[] u3) {
	Complex k1=u3[0].times(u2[1]).minus(u3[1].times(u2[0]));
	Complex k2=u3[0].times(u1[1]).minus(u3[1].times(u1[0]));
	return new Mobius(k1.times(u1[1]),k1.times(u1[0]).times(-1.0),
			k2.times(u2[1]),k2.times(u2[0]).times(-1.0));
}

static Complex[] schPt(double re,double im) {
	return new Complex[] {new Complex(re,im),new Complex(1.0)};
}

// ---------------------------------------------------------------------
//  Layout by face frames
// ---------------------------------------------------------------------

/**
 * Lay out circles along 'layoutOrder'. Frame of a face: the Mobius
 * taking base circles B0,B1,B2 to the circles of h0.origin,
 * h0.next.origin, h0.next.next.origin. Crossing edge e (B0-vertex to
 * B1-vertex of the frame) into its twin's face: m' = m*Msinv(s)*R,
 * with h0' = e.twin.next.next. Uses the schwarzians stored in the
 * halfedges.
 * @return max of layout inconsistency and tangency error; NaN on failure
 */
static double schLayout(PackDCEL pdcel,CirMatrix[] circle,String[] msg) {
	CirMatrix[] base={schDisc(new Complex(1,-SQ3),SQ3),
			schDisc(new Complex(1,SQ3),SQ3),schDisc(new Complex(-2,0),SQ3)};
	Complex[][] baseTan={schPt(1,0),schPt(-0.5,SQ3/2),schPt(-0.5,-SQ3/2)};
	// R: B0 -> fourth circle (center 4), B1 fixed, B2 -> B0
	Mobius R=schMob3(baseTan,new Complex[][]
			{schPt(2.5,SQ3/2),schPt(1,0),schPt(2.5,-SQ3/2)});
	double c3=Math.cos(Math.PI/3), s3=Math.sin(Math.PI/3);
	Mobius rotP=new Mobius(new Complex(c3,s3),new Complex(0),new Complex(0),new Complex(c3,-s3));
	Mobius rotM=new Mobius(new Complex(c3,-s3),new Complex(0),new Complex(0),new Complex(c3,s3));

	if (pdcel.layoutOrder==null || pdcel.layoutOrder.size()==0) {
		msg[0]="no 'layoutOrder'";
		return Double.NaN;
	}
	int F=pdcel.faceCount;
	Mobius[] frame=new Mobius[F+1];     // indexed by faceIndx
	HalfEdge[] frameH0=new HalfEdge[F+1];
	Mobius[] fixed={R,rotP,rotM};
	double consist=0.0;
	Iterator<HalfEdge> lit=pdcel.layoutOrder.iterator();
	HalfEdge first=lit.next();
	frame[first.face.faceIndx]=new Mobius(); // identity: first face is the base face
	frameH0[first.face.faceIndx]=first;
	consist=Math.max(consist,schPlaceFace(frame[first.face.faceIndx],first,base,circle));
	while (lit.hasNext()) {
		HalfEdge he=lit.next();
		// 'side' is the halfedge whose face is still to be laid out
		HalfEdge side;
		if (frame[he.face.faceIndx]==null)
			side=he;
		else if (frame[he.twin.face.faceIndx]==null)
			side=he.twin;
		else
			continue; // both faces already laid out
		double c;
		if (frame[side.twin.face.faceIndx]!=null) // usual case: cross the edge
			c=schCross(side.twin,frame,frameH0,fixed,base,circle,msg);
		else {
			// 'layoutOrder' only guarantees that the end circles of 'he' are
			// placed, not that the face across 'he' is laid out; so walk
			// around an end vertex from a face that is, to reach 'side.face'.
			c=schFrameAround(side.origin,side.face,frame,frameH0,fixed,base,circle,msg);
			if (Double.isNaN(c))
				c=schFrameAround(side.next.origin,side.face,frame,frameH0,fixed,base,circle,msg);
		}
		if (Double.isNaN(c)) {
			if (msg[0].length()==0)
				msg[0]="could not reach the face of edge "+he.edgeIndx+" in 'layoutOrder'";
			return Double.NaN;
		}
		consist=Math.max(consist,c);
	}
	for (int v=1;v<circle.length;v++)
		if (circle[v]==null) {
			msg[0]="vertex "+v+" not reached by 'layoutOrder'";
			return Double.NaN;
		}
	return Math.max(consist,schTangencyError(pdcel,circle));
}

/**
 * Lay out the face across halfedge 'e' (that is, 'e.twin.face') from
 * the frame of 'e.face': rotate the frame so 'e' runs from its B0-vertex
 * to its B1-vertex, then m' = m*Msinv(s)*R, with h0' = e.twin.next.next.
 * @param fixed Mobius[], {R, rotP, rotM}
 * @return discrepancy with circles already placed; NaN on error
 */
static double schCross(HalfEdge e,Mobius[] frame,HalfEdge[] frameH0,Mobius[] fixed,
		CirMatrix[] base,CirMatrix[] circle,String[] msg) {
	int f=e.face.faceIndx;
	int g=e.twin.face.faceIndx;
	Mobius m=frame[f];
	HalfEdge b0=frameH0[f];
	if (e==b0.next)
		m=(Mobius)m.rmultby(fixed[1]);
	else if (e==b0.next.next)
		m=(Mobius)m.rmultby(fixed[2]);
	else if (e!=b0) {
		msg[0]="face bookkeeping error at edge "+e.edgeIndx;
		return Double.NaN;
	}
	double s=e.getSchwarzian();
	Mobius mg=(Mobius)((Mobius)m.rmultby(new Mobius(1-s,s,-s,1+s))).rmultby(fixed[0]);
	mg.normalize();
	frame[g]=mg;
	frameH0[g]=e.twin.next.next;
	return schPlaceFace(mg,frameH0[g],base,circle);
}

/**
 * Lay out faces around 'vert', counterclockwise, starting from one that
 * is already laid out, until 'target' (a face of 'vert') is laid out.
 * Face j around 'vert' is the face of spoke j; it reaches face j+1 by
 * crossing spoke j+1 (whose twin lies in face j).
 * @return largest discrepancy with circles already placed; NaN if no
 *   face around 'vert' is laid out yet
 */
static double schFrameAround(Vertex vert,DcelFace target,Mobius[] frame,HalfEdge[] frameH0,
		Mobius[] fixed,CirMatrix[] base,CirMatrix[] circle,String[] msg) {
	HalfEdge[] spokes=vert.spokes;
	int n=spokes.length;
	int j0=-1;
	for (int j=0;j<n && j0<0;j++)
		if (frame[spokes[j].face.faceIndx]!=null)
			j0=j;
	if (j0<0)
		return Double.NaN;
	double worst=0.0;
	for (int step=0;step<n && frame[target.faceIndx]==null;step++) {
		HalfEdge nextSpoke=spokes[(j0+step+1)%n];
		if (frame[nextSpoke.face.faceIndx]==null) {
			double c=schCross(nextSpoke.twin,frame,frameH0,fixed,base,circle,msg);
			if (Double.isNaN(c))
				return Double.NaN;
			worst=Math.max(worst,c);
		}
	}
	return (frame[target.faceIndx]!=null) ? worst : Double.NaN;
}

/** Set circles of a face from its frame; return discrepancy with circles already set. */
static double schPlaceFace(Mobius m,HalfEdge h0,CirMatrix[] base,CirMatrix[] circle) {
	double worst=0.0;
	HalfEdge he=h0;
	for (int j=0;j<3;j++) {
		int v=he.origin.vertIndx;
		CirMatrix C=schApply(m,base[j]);
		if (circle[v]==null)
			circle[v]=C;
		else {
			double dmax=Math.max(Math.max(Math.abs(C.a.x-circle[v].a.x),C.b.minus(circle[v].b).abs()),
					Math.abs(C.d.x-circle[v].d.x));
			double nrm=Math.max(Math.max(Math.abs(C.a.x),C.b.abs()),Math.abs(C.d.x));
			worst=Math.max(worst,dmax/nrm);
		}
		he=he.next;
	}
	return worst;
}

/** Max over edges of |angle between centers - (r_v + r_w)|. */
static double schTangencyError(PackDCEL pdcel,CirMatrix[] circle) {
	double worst=0.0;
	for (int h=1;h<=pdcel.edgeCount;h++) {
		HalfEdge he=pdcel.edges[h];
		double[] cv=schCap(circle[he.origin.vertIndx]);
		double[] cw=schCap(circle[he.twin.origin.vertIndx]);
		double[] a=schUnit(cv[0],cv[1]);
		double[] b=schUnit(cw[0],cw[1]);
		double c=a[0]*b[0]+a[1]*b[1]+a[2]*b[2];
		worst=Math.max(worst,Math.abs(Math.acos(Math.max(-1,Math.min(1,c)))-cv[2]-cw[2]));
	}
	return worst;
}


}
